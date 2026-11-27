// Package mysql 实现 domain/repository 端口。唯一写 SQL 的地方。
// 事务经 context 传播: TxManager.WithinTx 把 *gorm.DB 挂到 ctx, dbFrom 解析出来,
// 故所有 repo 方法只需 ctx, 不在签名里泄漏 *gorm.DB。
package mysql

import (
	"context"
	"fmt"
	"time"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"

	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// nowMilli 当前毫秒时间戳。库内 BIGINT 时间列统一用毫秒口径(软删除戳、失败台账等), 故下沉到共享层。
func nowMilli() int64 { return time.Now().UnixMilli() }

// 合法毫秒时间戳区间：2020-01-01 与 2100-01-01。
// 目的是兜住"非毫秒"的脏值（例如把 YYYYMMDDHHMMSS 当成整数写进来 ≈ 2.0e13、秒级 ≈ 1.7e9、0），
// 这类值会让一切按 updated_at 的时间窗审计/增量失效（2026-11-23 实测有 322 行中招）。
const (
	tsMinValidMilli int64 = 1577836800000
	tsMaxValidMilli int64 = 4102444800000
)

// guardMilli 把非法时间戳纠正为"当前毫秒"。写入侧统一过一道闸，防人工 SQL / 临时脚本污染。
func guardMilli(v int64) int64 {
	if v < tsMinValidMilli || v > tsMaxValidMilli {
		return nowMilli()
	}
	return v
}

// conditionalUpsert "源站给不出时保留本地旧值"的列 → 冲突时的赋值表达式。
//
// 背景: 采集 upsert 原先是齐刷刷的 `col = VALUES(col)` 覆盖写, 于是一旦源站这次没给数据
// (vod_pubdate 覆盖仅 38%、vod_douban_id 约 59%), 本地已有的值(榜单回填的 db_id、补上的
// db_score、上一轮采到的 pub_date)就会被一条空值/0 抹掉 —— 白做。
//
// 这些列都是"源站与本地都会写同一列"的性质, 故冲突时按条件表达式取舍:
// db_id / db_score 以**本地已查到的值为准**(源站只兜底), 其余仍在源站给出有效值时采用源站值。
//
// hot_score 是这一族里唯一的"本地派生列": 它由 domain.HotScore(年份/在播/口碑, 单位 0.1 分)
// 算得, 没有源站对应字段, 但它**会随内容变化**(在播片完结、源站补出评分/年份) —— 若像 hot_rank 那样
// 完全排除, 榜外片的兜底分就会永远停在入库那一刻。故走 IF(hot_rank = 0, VALUES(hot_score), hot_score):
// 榜外片随采集自动刷新, 在榜片保留含榜位分的合成分, 两边都不丢。
//
// 刻意不做"全表所有列都加保护": 那会让源站主动清空 / 失效的字段(过期简介、失效封面)
// 永远滞留旧值。当前只有下面这四列存在"源站空、本地有"的情形。
// year 不在此表: 它有独立的**上限钳制**(见 yearUpsertExpr), 单列单函数以便跨年现算。
var conditionalUpsert = map[string]string{
	// db_id / db_score：源站值**只作兜底**（2026-11-27 用户口径）。
	// 源站的 vod_douban_id / 详情页评分既不保证准确也不保证实时，而榜单回填(db_id_src=1)、
	// 管理端手工获取(db_id_src=2)、豆瓣定时同步得到的值才是"我们自己查的"。
	// 故本地已有值时不覆盖；唯一例外是本地 db_id 本身也来自源站(db_id_src=0)，
	// 允许源站自我修正 —— 否则一旦源站当年写错，永远无法自愈。
	"db_id":    "IF(VALUES(db_id) > 0 AND (db_id = 0 OR db_id_src = 0), VALUES(db_id), db_id)",
	"db_score": "IF(VALUES(db_score) > 0 AND db_score = 0, VALUES(db_score), db_score)",
	"pub_date": "IF(VALUES(pub_date) <> '', VALUES(pub_date), pub_date)",
	// hot_score 由 db_score 参与合成：只有在"采纳了源站评分"时才重算，
	// 保留本地评分时也保留与之匹配的旧热度分（否则会出现分是我们查的、热度却按源站分的错配）。
	"hot_score": "IF(hot_rank = 0 AND (db_score = 0 OR VALUES(db_score) = db_score), VALUES(hot_score), hot_score)",
}

// lockedMetaCols info_locked=1 时受保护的列。
//
// 只有 **year**：这是我们唯一会主动改写的元数据列（年份核实任务 SetYear）。
// db_id / db_score 不在此列 —— 它们已有各自更强的规则（源站只兜底，见 conditionalUpsert）；
// name / sub_title / actor / director / writer / content / remarks 我们从不改写，
// 由源站作权威，套上保护只会让源站正常的片名/简介更新失效（2026-11-27 用户口径）。
var lockedMetaCols = map[string]bool{"year": true}

// lockedMetaExpr 锁定行的冲突赋值表达式（只对 movie 表拼，movie_search 无 info_locked 列）。
func lockedMetaExpr(col string) string {
	if col == "year" {
		// 年份是数值列：本地 >0 就保留，本地为 0 时仍按越界钳制取源站值
		return "IF(info_locked = 1 AND year > 0, year, " + yearUpsertExpr() + ")"
	}
	return "IF(info_locked = 1 AND " + col + " <> '', " + col + ", VALUES(" + col + "))"
}

// maxValidYear 当前允许的最大合法年份: 东八区"今年+1"(与 search_repo 的 Year 筛选选项、
// orderLatestSQL 排序钳制同一口径)。源站脏年份(线上实测 2028×5 / 2030×11 / 9999×1、9909×1)
// 超过它 → upsert 视为无效保留本地值, 避免重采把人工按豆瓣/网络数据修正过的年份写回脏值。
// 每次构建 upsert 子句时现算, 跨年不依赖进程重启。
func maxValidYear() int {
	// 月份感知（2026-11-25 用户要求）：只有 **12 月**才容忍「今年+1」——
	// 12 月时明年待映的片子已开始录入；1~11 月出现"今年+1"基本可判定为源站脏年。
	now := time.Now().In(cstZone)
	if now.Month() == time.December {
		return now.Year() + 1
	}
	return now.Year()
}

// yearUpsertExpr year 列的冲突赋值表达式: 源站年份合法(>0 且 ≤ 今年+1)才采用, 否则保留本地。
// 下限 >0 沿用原判定; 上限即 maxValidYear。IF() 内只拼 int, 无注入面。
func yearUpsertExpr() string {
	// 三分支（2026-11-25 用户反馈「脏年影响最新上线真实性」后收紧）：
	//   源站没给年份(VALUES<=0)      → 保留旧值（不能把已有合法年份擦掉）
	//   源站给的年份合法(<=今年+1)   → 采用
	//   源站给的年份越界(脏年)        → 置 0（**不再保留脏旧值**，否则脏值会永久粘住）
	return fmt.Sprintf("IF(VALUES(year) <= 0, year, IF(VALUES(year) <= %d, VALUES(year), 0))", maxValidYear())
}

// fillHotScore 物化待写入行的**兜底**热度分(不含榜位分) —— 只在 INSERT 时生效:
// ODKU 侧 hot_score 走上面的条件表达式(在榜行保留合成分)。
// 没有这一步, 新采入库/后台新加的片会一直挂着 0 分, 在"热度优先"里沉到最底(最长要到次日 04:00
// 的榜单刷新才被修正)。榜单刷新任务之后会把在榜片的 hot_score 覆盖为 榜位分 + 兜底分。
func fillHotScore(m *entity.Movie, now time.Time) {
	m.HotScore = domain.HotScore(0, m.Area, m.Year, m.Remarks, m.DbScore, now)
}

// fillHotScoreSearch 同 fillHotScore, 作用于读模型行(两表同列同口径)。
func fillHotScoreSearch(m *entity.MovieSearch, now time.Time) {
	m.HotScore = domain.HotScore(0, m.Area, m.Year, m.Remarks, m.DbScore, now)
}

// upsertAssignments 构造 ON DUPLICATE KEY UPDATE 的赋值列表:
// 常规列 `col = VALUES(col)` 覆盖, conditionalUpsert 里的列改走上述条件表达式。
// 入参切片本身仍是 upsert 列清单的唯一来源(反射测试校验的也是它), 此处不改变其口径。
//
// 用带序的 clause.Set 而非 clause.Assignments(map 遍历顺序随机), 让生成的 SQL 稳定可核对。
func upsertAssignments(cols []string, withLock bool) clause.Set {
	out := make([]clause.Assignment, 0, len(cols))
	for _, c := range cols {
		expr := "VALUES(" + c + ")"
		if withLock && lockedMetaCols[c] {
			expr = lockedMetaExpr(c)
		} else if c == "year" {
			expr = yearUpsertExpr()
		} else if e, ok := conditionalUpsert[c]; ok {
			expr = e
		}
		out = append(out, clause.Assignment{Column: clause.Column{Name: c}, Value: gorm.Expr(expr)})
	}
	return clause.Set(out)
}

type ctxTxKey struct{}

// dbFrom 返回当前 ctx 应使用的 *gorm.DB: 事务中用事务连接, 否则用基础连接(均绑定 ctx)。
func dbFrom(ctx context.Context, base *gorm.DB) *gorm.DB {
	if tx, ok := ctx.Value(ctxTxKey{}).(*gorm.DB); ok && tx != nil {
		return tx
	}
	return base.WithContext(ctx)
}

type txManager struct{ db *gorm.DB }

// NewTxManager 构造事务管理器。
func NewTxManager(db *gorm.DB) repository.TxManager { return &txManager{db: db} }

func (m *txManager) WithinTx(ctx context.Context, fn func(ctx context.Context) error) error {
	if _, ok := ctx.Value(ctxTxKey{}).(*gorm.DB); ok {
		return fn(ctx) // 已在事务中, 复用(嵌套调用安全)
	}
	return m.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		return fn(context.WithValue(ctx, ctxTxKey{}, tx))
	})
}
