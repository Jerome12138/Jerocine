package mysql

import (
	"context"
	"errors"
	"fmt"
	"log"
	"sort"
	"strconv"
	"strings"
	"time"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"

	"server/internal/bloburl"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

type searchRepo struct{ db *gorm.DB }

// cstZone 东八区。线上服务器可能为 UTC, 跨年边界(元旦前后)按中国时间算"今年",
// 避免年份选项在 1 月 1 日附近少算"明年"。
var cstZone = time.FixedZone("CST", 8*3600)

// NewSearchRepository 构造物化卡片/检索宽表仓储。
func NewSearchRepository(db *gorm.DB) repository.SearchRepository { return &searchRepo{db: db} }

// 排序键 —— 白名单(filter 的 sort 参数)、分类页三榜、首页全站热榜共用同一处定义, 避免两处漂移。
//
//	orderHot    热度优先: 主键是实测的 hot_score(见 service/hot_service.go), 后三级只做同分 tiebreak。
//	            列顺序与 000020 建的 idx_hot(hot_score, year, update_stamp, mid) 完全一致 → 走索引不 filesort。
//	orderScore  评分优先: db_score 无索引(存量如此), 但只取前 N + 分类页 10 分钟缓存, 可接受。
//	orderRecent 最近更新: 源站最近动过它的时间。
const (
	orderHot    = "hot_score DESC, year DESC, update_stamp DESC, mid DESC"
	orderScore  = "db_score DESC, year DESC, mid DESC"
	orderRecent = "update_stamp DESC"
)

// orderLatestSQL 最新上线: 原为 release_stamp(= 源站录入时间, 受 2023 老片补录污染), 改用
// year + pub_date(源站上映日期, 精度自描述且字典序=时间序), 末级才回退 update_stamp。
//
// 年份钳制(2026-11-07): 与 Year 筛选选项同一口径 —— 东八区"今年+1"为上限(见 TagOptions maxYear)。
// 线上存在源站脏年份(2028×5 / 2030×11 / 9999×1), 直排 `year DESC` 会让它们恒霸"最新上线"首位;
// 超限行 year 按 0、pub_date 按 ” 参与排序(一并沉底), 数据不删、只是不再进榜单头。
// 每次调用现算上限, 跨年不依赖进程重启。IF() 内只拼 int, 无注入面。
func orderLatestSQL() string {
	// ⚠️ 「最新上线」排序的钳制阈值用**今年**，而不是 maxValidYear（今年+1）。
	// 原因（2026-11-25 用户反馈）：上限放到"今年+1"会让**未来年份的片子排在所有真实新片之上**，
	// 直接破坏"最新上线"的真实性；而年份*筛选项*仍保留到今年+1（明年待映的片子要能被筛到）。
	// 越界年份统一按 0 处理（沉到真实年份之后）。
	// 与 maxValidYear() 保持同一阈值（月份感知），避免两套规则漂移
	yearCap := maxValidYear()
	return fmt.Sprintf(
		"IF(year > %d, 0, year) DESC, IF(year > %d, '', pub_date) DESC, update_stamp DESC",
		yearCap, yearCap)
}

// orderForSpec 排序列白名单(防注入) → ORDER BY 片段; ok=false 表示未识别(调用方各自兜底:
// 影片筛选回退热度 defaultSort, 公开搜索回退 orderRecent 沿旧习)。旧值(hits / db_score /
// release_stamp)保留为别名: 前端与 Android TV 已发出的链接、以及 TV 端硬编码的旧 value 都要继续工作。
func orderForSpec(sort string) (string, bool) {
	switch sort {
	case "hot", "hits": // hits = 旧值(人气排序)
		return orderHot, true
	case "score", "db_score": // db_score = 旧值(评分排序)
		return orderScore, true
	case "latest", "release_stamp": // release_stamp = 旧值(最新上映)
		return orderLatestSQL(), true
	case "update_stamp", "recent":
		return orderRecent, true
	default:
		return "", false
	}
}

// defaultSort 未指定 / 无法识别时的排序键。2026-09-16 起默认"热度优先"(原为最近更新):
// 排序维度不再有"全部"态, 前端默认传 hot, 这里兜底老链接 / API 直调无 sort 的场景。
const defaultSort = orderHot

func orderForClassify(s repository.ClassifySort) string {
	switch s {
	case repository.SortLatest:
		return orderLatestSQL()
	case repository.SortHot:
		return orderHot
	case repository.SortScore:
		return orderScore
	default:
		return orderRecent
	}
}

// applyDeleted 追加软删态条件。公开读路径一律传零值(仅未删), 后台回收站传 DeletedOnly。
func applyDeleted(q *gorm.DB, mode int) *gorm.DB {
	switch mode {
	case repository.DeletedOnly:
		return q.Where("deleted_at > 0")
	case repository.DeletedInclude:
		return q // 不限(后台"全部")
	default:
		return q.Where("deleted_at = 0")
	}
}

// hiddenCats 查出"影片不可见分类"的 id 集, 分两组供 pid/cid 两列分别 NOT IN:
//   - pids(顶级 id): 子分类影片的 pid 恒为父顶级 id, 靠它隐藏"影片不可见顶级"下的子分类影片;
//   - cids(全部不可见 id, 顶级+子级): 直挂影片(cid=分类自身)可能在顶级(pid=0, XML 源/
//     maccms type_id_1=0 的直挂写法)也可能在子级, 统一按 cid 排除才不漏。
//
// 注意与 category.show(菜单显隐)的分工: show 只管导航菜单, 影片照常可搜可列表;
// film_visible 才是根本上的影片可见性。两者独立开关。
//
// 分类表只有几十行, 直接每请求现查 —— 换取后台开关即时生效, 不需要任何失效联动
// (分类树/聚合缓存仍走各自的 TTL 与 InvalidateCategory)。
func (r *searchRepo) hiddenCats(ctx context.Context) (pids, cids []int64) {
	return hiddenCatPairs(ctx, r.db)
}

// hiddenCatPairs 影片不可见分类(film_visible=false)的 pid/cid 集合 —— searchRepo 与
// movieRepo(MidsByActor 演员归集, 2026-11-07 审查修复)共用的唯一实现, 防两处漂移。
func hiddenCatPairs(ctx context.Context, db *gorm.DB) (pids, cids []int64) {
	var rows []struct {
		Id          int64
		Pid         int64
		FilmVisible bool
	}
	if err := db.WithContext(ctx).Table("category").Select("id, pid, film_visible").Scan(&rows).Error; err != nil {
		// 查询失败宁可不滤(与旧行为一致), 不连累列表; 记日志便于发现。
		log.Printf("search_repo: 查影片不可见分类失败, 本请求跳过过滤: %v", err)
		return nil, nil
	}
	for _, c := range rows {
		if c.FilmVisible {
			continue
		}
		cids = append(cids, c.Id)
		if c.Pid == 0 {
			pids = append(pids, c.Id)
		}
	}
	return pids, cids
}

// excludeHidden 追加"剔除隐藏分类影片"条件。公开出口统一走这里; 失败/无隐藏分类时原样返回。
func (r *searchRepo) excludeHidden(ctx context.Context, q *gorm.DB) *gorm.DB {
	pids, cids := r.hiddenCats(ctx)
	if len(pids) > 0 {
		q = q.Where("pid NOT IN ?", pids)
	}
	if len(cids) > 0 {
		q = q.Where("cid NOT IN ?", cids)
	}
	return q
}

// searchUpsertCols 采集回写读模型时参与 ON DUPLICATE KEY UPDATE 的列。
// 与 movieUpsertCols 同口径: 排除 mid(冲突键)、created_at(首存时间)、deleted_at(软删标记),
// 保证源站重推不会让已删影片在列表/检索里复活; db_score / year / pub_date / hot_score 走条件更新
// (见 base.go 的 conditionalUpsert), 源站给不出时保留本地值。
// 由 TestSearchUpsertColsCoverEntity 反射校验。
var searchUpsertCols = []string{
	"cid", "pid", "name", "sub_title", "c_name", "class_tag",
	"area", "language", "year", "pub_date", "initial", "name_pinyin", "state", "remarks",
	"db_score", "hits", "hot_score", "cover", "release_stamp", "update_stamp", "updated_at",
}

// searchUpsertExclude 见 searchUpsertCols 注释。backdrop 由 TMDB worker 双写回填, 采集不覆盖;
// hot_rank / hot_rank_at / hot_board / db_id_src 由豆瓣榜单任务写入, 同属"本地计算列"(hot_score 例外:
// 它随年份/在播/口碑变化, 走 IF(hot_rank = 0, ...) 条件更新, 在榜行不会被抹)。
var searchUpsertExclude = map[string]bool{
	"mid": true, "created_at": true, "deleted_at": true, "backdrop": true,
	"hot_rank": true, "hot_rank_at": true, "hot_board": true, "db_id_src": true,
}

// searchUpsertClause 冲突时按内容列更新(常规列 VALUES(col) + 条件更新列)。
func searchUpsertClause() clause.OnConflict {
	return clause.OnConflict{
		Columns:   []clause.Column{{Name: "mid"}},
		DoUpdates: upsertAssignments(searchUpsertCols, false),
	}
}

func (r *searchRepo) GetByMid(ctx context.Context, mid int64) (*entity.MovieSearch, error) {
	var m entity.MovieSearch
	err := applyDeleted(dbFrom(ctx, r.db), repository.DeletedExclude).Where("mid = ?", mid).First(&m).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, domain.ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	return &m, nil
}

// CountCreatedSince 统计 created_at(毫秒) >= sinceMillis 的影片数(仪表盘今日/近一周新增, 不计已删)。
func (r *searchRepo) CountCreatedSince(ctx context.Context, sinceMillis int64) (int64, error) {
	var n int64
	err := applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), repository.DeletedExclude).
		Where("created_at >= ?", sinceMillis).Count(&n).Error
	return n, err
}

// CountCreatedByDay 按自然日分桶统计 created_at(毫秒) >= sinceMillis 的影片数（不计已删；仪表盘 sparkline）。
// created_at 是毫秒，FROM_UNIXTIME 按秒 → 先 DIV 1000；日期取 MySQL 会话时区（= 服务端本地）。
func (r *searchRepo) CountCreatedByDay(ctx context.Context, sinceMillis int64) ([]repository.DayCount, error) {
	var out []repository.DayCount
	err := applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), repository.DeletedExclude).
		Where("created_at >= ?", sinceMillis).
		Select("DATE_FORMAT(FROM_UNIXTIME(created_at DIV 1000), '%Y-%m-%d') AS date, COUNT(*) AS count").
		Group("date").Order("date ASC").Scan(&out).Error
	return out, err
}

// CountFilmsByCategory 各分类在架影片数(后台分类管理展示用): pid 维度与 cid 维度分开
// GROUP BY 计数, 软删排除。分类表几十行 × 两查, 管理页低频调用不加缓存。
// 口径: 子分类计数 = cids[子id]; 顶级计数 = pids[顶级id](其子分类影片, pid 恒为父顶级 id)
// + cids[顶级id](直挂影片, XML 源/maccms type_id_1=0 写法下 pid=0 只有 cid) ——
// 装配在 manage_service.ListCategories 合并, 两侧不会重复计数(pid 与 cid 恒不同值)。
func (r *searchRepo) CountFilmsByCategory(ctx context.Context) (pids, cids map[int64]int64, err error) {
	pids = map[int64]int64{}
	cids = map[int64]int64{}
	type row struct {
		Grp int64
		Cnt int64
	}
	for _, col := range []string{"pid", "cid"} {
		var rows []row
		err = applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), repository.DeletedExclude).
			Select(col + " AS grp, COUNT(*) AS cnt").Group(col).Scan(&rows).Error
		if err != nil {
			return nil, nil, err
		}
		for _, rw := range rows {
			if col == "pid" {
				pids[rw.Grp] = rw.Cnt
			} else {
				cids[rw.Grp] = rw.Cnt
			}
		}
	}
	return pids, cids, nil
}

func (r *searchRepo) GetByMids(ctx context.Context, mids []int64) ([]entity.MovieSearch, error) {
	if len(mids) == 0 {
		return nil, nil
	}
	var out []entity.MovieSearch
	if err := applyDeleted(dbFrom(ctx, r.db), repository.DeletedExclude).Where("mid IN ?", mids).Find(&out).Error; err != nil {
		return nil, err
	}
	// 按入参 mids 顺序回排 (保持推荐/批量取的顺序)
	idx := make(map[int64]entity.MovieSearch, len(out))
	for _, m := range out {
		idx[m.Mid] = m
	}
	ordered := make([]entity.MovieSearch, 0, len(out))
	for _, id := range mids {
		if m, ok := idx[id]; ok {
			ordered = append(ordered, m)
		}
	}
	return ordered, nil
}

func (r *searchRepo) TopByPidSorted(ctx context.Context, pid int64, s repository.ClassifySort, limit int) ([]entity.MovieSearch, error) {
	if limit <= 0 {
		limit = 14
	}
	var out []entity.MovieSearch
	// 一级分类口径 = pid=X(子分类影片, pid 恒为父顶级 id) OR cid=X(直挂影片: XML 源与
	// maccms type_id_1=0 的写法里直挂影片 pid=0、只有 cid=X, 只按 pid 查会整类漏光)。
	// pid=隐藏分类时 (pid=? AND pid NOT IN ?) 恒空 —— 隐藏分类页即空榜(导航也不可达)。
	q := r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db), repository.DeletedExclude)).
		Where("(pid = ? OR cid = ?)", pid, pid)
	if s == repository.SortLatest {
		// 「最新上线」过滤掉**预告片 / 未上映**（2026-11-25 用户要求）：
		//  - name 带预告标记（源站以 [预告片]/[预告] 结尾）
		//  - year 超过今年（尚未上映，不属于"已上线"；year=0 未知的保留，不误杀）
		// 注意：只加在 SortLatest 上，hot/score 等其它排序不受影响。
		q = q.Where("name NOT LIKE ? AND (year <= 0 OR year <= ?)",
			"%[预告%", time.Now().In(cstZone).Year())
	}
	err := q.Order(orderForClassify(s)).Limit(limit).Find(&out).Error
	return out, err
}

// TopHotAll 全站跨类别热榜 —— 首页「热门榜单」行(不按 pid)。与分类页排行榜共用 orderHot,
// 但口径不同: 这里混排全站, 那里只看该分类(见 docs/榜单热度方案 §8.1①)。
func (r *searchRepo) TopHotAll(ctx context.Context, limit int) ([]entity.MovieSearch, error) {
	if limit <= 0 {
		limit = 14
	}
	var out []entity.MovieSearch
	err := r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db), repository.DeletedExclude)).
		Order(orderHot).Limit(limit).Find(&out).Error
	return out, err
}

// TopScoreByPid 该一级分类的高分榜。
//
// 口径(方案 §3.5): db_score > 0 且排除"解说" —— 用**片名内容**判定解说(实测与 c_name 口径
// 21,479 vs 21,502 等价), 不依赖任何分类 id: 切源重建分类树后判据依然成立。
// **不设分数下限**: 榜单本就只分页显示前面, 排序天然让高分在前, 门槛纯属多余
// (分类筛选页更不该被 ≥8 卡掉)。
func (r *searchRepo) TopScoreByPid(ctx context.Context, pid int64, limit int) ([]entity.MovieSearch, error) {
	if limit <= 0 {
		limit = 14
	}
	var out []entity.MovieSearch
	// 一级分类口径同 TopByPidSorted: pid=X(子分类影片) OR cid=X(直挂影片)。
	err := r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db), repository.DeletedExclude)).
		Where("(pid = ? OR cid = ?) AND db_score > 0 AND name NOT LIKE ?", pid, pid, "%解说%").
		Order(orderScore).Limit(limit).Find(&out).Error
	return out, err
}

// CountScoredByPid 该一级分类有评分的影片数 —— 分类页据此决定是否返回高分榜分区
// (为 0 则前端不渲染入口)。用运行时探测代替"体育/短剧/漫剧"白名单: 切源后自动正确。
func (r *searchRepo) CountScoredByPid(ctx context.Context, pid int64) (int64, error) {
	var n int64
	// 一级分类口径同 TopByPidSorted: pid=X(子分类影片) OR cid=X(直挂影片)。
	err := r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), repository.DeletedExclude)).
		Where("(pid = ? OR cid = ?) AND db_score > 0", pid, pid).Count(&n).Error
	return n, err
}

func (r *searchRepo) Filter(ctx context.Context, spec repository.FilterSpec, page repository.Page) ([]entity.MovieSearch, int64, error) {
	q := applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), spec.Deleted)
	// 仅公开口径剔除隐藏分类(后台回收站/全部要能看到一切; 管理端口径 IncludeHidden
	// 下"在架"也不剔除 —— 后台影片管理要求所有影片可见、可搜)。
	if spec.Deleted == repository.DeletedExclude && !spec.IncludeHidden {
		q = r.excludeHidden(ctx, q)
	}
	// 一级分类口径同 TopByPidSorted: pid=X(子分类影片) OR cid=X(直挂影片, XML 源 pid=0)。
	if spec.Pid > 0 {
		q = q.Where("(pid = ? OR cid = ?)", spec.Pid, spec.Pid)
	}
	if spec.Cid > 0 {
		q = q.Where("cid = ?", spec.Cid)
	}
	// 分类多选(后台级联筛选): 顶级分类的子分类影片 pid 恒为父顶级 id, 直挂影片 cid=分类
	// 自身 —— (pid IN ids OR cid IN ids) 一个条件同时覆盖两种归属, 与 (pid=X OR cid=X)
	// 的单选口径同源; excludeHidden 的 NOT IN 叠加其上, 公开口径下隐藏分类命中即被剔除。
	if len(spec.CatIDs) > 0 {
		q = q.Where("(pid IN ? OR cid IN ?)", spec.CatIDs, spec.CatIDs)
	}
	if spec.Area != "" {
		q = q.Where("area = ?", spec.Area)
	}
	if spec.Language != "" {
		q = q.Where("language = ?", spec.Language)
	}
	if spec.Year > 0 {
		q = q.Where("year = ?", spec.Year)
	}
	if spec.Plot != "" {
		q = q.Where("class_tag LIKE ?", "%"+spec.Plot+"%")
	}
	order, ok := orderForSpec(spec.Sort)
	if !ok {
		order = defaultSort
	}
	var total int64
	if err := q.Count(&total).Error; err != nil {
		return nil, 0, err
	}
	var out []entity.MovieSearch
	if err := q.Order(order).Limit(page.Limit()).Offset(page.Offset()).Find(&out).Error; err != nil {
		return nil, 0, err
	}
	return out, total, nil
}

// SearchKeyword 关键字检索。sort 为排序键(白名单 orderForSpec), 空/未识别回退
// update_stamp DESC —— 公开搜索历史行为恒为最近更新, 管理后台由 service 层显式传键。
func (r *searchRepo) SearchKeyword(ctx context.Context, keyword string, deleted int, includeHidden bool, sort string, page repository.Page) ([]entity.MovieSearch, int64, error) {
	keyword = strings.TrimSpace(keyword)
	if keyword == "" {
		return nil, 0, nil
	}
	// FULLTEXT ngram 布尔模式, 替代前导通配 LIKE 全表扫。
	match := "MATCH(name, sub_title) AGAINST (? IN BOOLEAN MODE)"
	q := applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), deleted)
	// 仅公开口径(未删)剔除隐藏分类影片 —— 搜索不能成为隐藏分类的漏出通道。
	// 管理端口径(includeHidden=true)放开: 后台要能列出/搜到所有影片(含隐藏分类的)。
	if deleted == repository.DeletedExclude && !includeHidden {
		q = r.excludeHidden(ctx, q)
	}
	if isAllAsciiLetters(keyword) {
		// 纯字母 → 可能是拼音首字母: 走 name_pinyin 前缀匹配, 同时兼容片名全文(英文名)。
		q = q.Where("name_pinyin LIKE ? OR "+match, strings.ToUpper(keyword)+"%", keyword)
	} else {
		q = q.Where(match, keyword)
	}
	order, ok := orderForSpec(sort)
	if !ok {
		order = orderRecent
	}
	var total int64
	if err := q.Count(&total).Error; err != nil {
		return nil, 0, err
	}
	var out []entity.MovieSearch
	// 相关性排序（仅公开搜索：调用方未显式指定排序时）：
	// 片名完全相等 > pinyin 缩写完全相等 > 片名前缀 > 片名包含 > 缩写前缀 > 其余。
	// 起因：短缩写（如 "cx"）会命中数百条，旧实现按"最新"排 ⇒ 目标片被埋进第 N 页，
	// 用户体感"搜不到"；同理"超人"这类精确片名也排不到前面。
	fq := q
	if !ok {
		// ⚠️ 两段必须**拼成同一个 ORDER BY**：若先 Clauses(OrderBy{Expression}) 再 Order(order)，
		// 后者的 AddClause 会**整体覆盖**前者的表达式（这是线上「排序不生效」的真正根因；
		// 单独用 Order(clause.Expr) 也会被静默忽略）。
		rel := relevanceOrderExpr(keyword)
		rel.SQL = rel.SQL + ", " + order
		fq = fq.Clauses(clause.OrderBy{Expression: rel})
	} else {
		fq = fq.Order(order)
	}
	if err := fq.Limit(page.Limit()).Offset(page.Offset()).Find(&out).Error; err != nil {
		return nil, 0, err
	}
	return out, total, nil
}

// relevanceOrderExpr 公开搜索的相关性排序表达式（未显式指定排序时使用）：
// 片名完全相等 > pinyin 缩写完全相等 > 片名前缀 > 片名包含 > 缩写前缀 > 其余。
//
// 抽成独立函数只为**可测**：占位符与 Vars 的顺序一旦错位，MySQL 不会报错、只会静默排错，
// 所以由 search_repo_order_test.go 逐项钉住顺序。
func relevanceOrderExpr(keyword string) clause.Expr {
	upper := strings.ToUpper(keyword)
	return clause.Expr{
		SQL: `CASE
        WHEN name = ? THEN 0
        WHEN name_pinyin = ? THEN 1
        WHEN name LIKE ? THEN 2
        WHEN name LIKE ? THEN 3
        WHEN name_pinyin LIKE ? THEN 4
        ELSE 5 END`,
		Vars: []interface{}{
			keyword,             // name = ?
			upper,               // name_pinyin = ?
			keyword + "%",       // name LIKE ?
			"%" + keyword + "%", // name LIKE ?
			upper + "%",         // name_pinyin LIKE ?
		},
	}
}

// isAllAsciiLetters 关键字是否全为 ASCII 字母(可能是拼音首字母串)。
func isAllAsciiLetters(s string) bool {
	if s == "" {
		return false
	}
	for _, r := range s {
		if !(r >= 'a' && r <= 'z') && !(r >= 'A' && r <= 'Z') {
			return false
		}
	}
	return true
}

// BackfillNamePinyin 回填 movie_search.name_pinyin(仅空值且有片名的行), 让首字母搜索覆盖存量数据。
// film_api 启动时后台调用一次; 分批事务更新, 幂等(只挑空值行, 故重复调用安全)。
func BackfillNamePinyin(ctx context.Context, db *gorm.DB, batch int) (int, error) {
	if batch <= 0 {
		batch = 500
	}
	type row struct {
		Mid  int64
		Name string
	}
	total := 0
	for {
		var rows []row
		if err := db.WithContext(ctx).Model(&entity.MovieSearch{}).
			Select("mid", "name").
			Where("name_pinyin = '' AND name <> ''").
			Limit(batch).Find(&rows).Error; err != nil {
			return total, err
		}
		if len(rows) == 0 {
			break
		}
		err := db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
			for _, x := range rows {
				py := domain.NameInitials(x.Name)
				if py == "" {
					py = "-" // 无可派生首字母(纯符号名): 占位, 避免反复命中空值条件死循环
				}
				if e := tx.Model(&entity.MovieSearch{}).Where("mid = ?", x.Mid).
					Update("name_pinyin", py).Error; e != nil {
					return e
				}
			}
			return nil
		})
		if err != nil {
			return total, err
		}
		total += len(rows)
		if len(rows) < batch {
			break
		}
	}
	return total, nil
}

func (r *searchRepo) Related(ctx context.Context, seed repository.RelatedSeed, candidateLimit int) ([]entity.MovieSearch, error) {
	if candidateLimit <= 0 {
		candidateLimit = 200
	}
	// 同分类 + (名称近似 OR 标签命中), 不再 ORDER BY RAND(); 随机抽样在 service 内存里做。
	// 种子影片若在隐藏分类(直链进详情), 同分类候选也全在该分类内 → 一并剔除(相关推荐整行走空)。
	q := r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db).Model(&entity.MovieSearch{}), repository.DeletedExclude)).
		Where("cid = ? AND mid <> ?", seed.Cid, seed.Mid)
	conds := dbFrom(ctx, r.db)
	hasCond := false
	if name := strings.TrimSpace(seed.Name); name != "" {
		conds = conds.Or("name LIKE ?", "%"+name+"%")
		hasCond = true
	}
	for _, tag := range splitTags(seed.ClassTag) {
		conds = conds.Or("class_tag LIKE ?", "%"+tag+"%")
		hasCond = true
	}
	if hasCond {
		q = q.Where(conds)
	}
	var out []entity.MovieSearch
	err := q.Limit(candidateLimit).Find(&out).Error
	return out, err
}

func (r *searchRepo) Upsert(ctx context.Context, m *entity.MovieSearch) error {
	fillHotScoreSearch(m, time.Now())
	cover, backdrop := m.Cover, m.Backdrop // 落库存裸 key, 写完还原(见 internal/bloburl)
	m.Cover, m.Backdrop = bloburl.ToKey(cover), bloburl.ToKey(backdrop)
	err := dbFrom(ctx, r.db).Clauses(searchUpsertClause()).Create(m).Error
	m.Cover, m.Backdrop = cover, backdrop
	return err
}

func (r *searchRepo) BatchUpsert(ctx context.Context, list []entity.MovieSearch) error {
	if len(list) == 0 {
		return nil
	}
	now := time.Now()
	orig := make([][2]string, len(list))
	for i := range list {
		fillHotScoreSearch(&list[i], now)
		orig[i] = [2]string{list[i].Cover, list[i].Backdrop}
		list[i].Cover = bloburl.ToKey(list[i].Cover)
		list[i].Backdrop = bloburl.ToKey(list[i].Backdrop)
	}
	err := dbFrom(ctx, r.db).Clauses(searchUpsertClause()).CreateInBatches(list, 200).Error
	for i := range list {
		list[i].Cover, list[i].Backdrop = orig[i][0], orig[i][1]
	}
	return err
}

func (r *searchRepo) Delete(ctx context.Context, mid int64) error {
	return dbFrom(ctx, r.db).Where("mid = ?", mid).Delete(&entity.MovieSearch{}).Error
}

func (r *searchRepo) SoftDelete(ctx context.Context, mid, deletedAt int64) error {
	if deletedAt <= 0 {
		deletedAt = nowMilli()
	}
	return dbFrom(ctx, r.db).Model(&entity.MovieSearch{}).
		Where("mid = ?", mid).
		Update("deleted_at", deletedAt).Error
}

func (r *searchRepo) Restore(ctx context.Context, mid int64) error {
	return dbFrom(ctx, r.db).Model(&entity.MovieSearch{}).
		Where("mid = ?", mid).
		Update("deleted_at", 0).Error
}

// UpdateBackdrop 回填横图读模型列(与 movie.backdrop 由 worker 双写同步)。
func (r *searchRepo) UpdateBackdrop(ctx context.Context, mid int64, url string) error {
	return dbFrom(ctx, r.db).Model(&entity.MovieSearch{}).
		Where("mid = ?", mid).
		Update("backdrop", bloburl.ToKey(url)).Error // 列级更新旁路 hook, 显式剥成裸 key
}

// SyncDeletedFromMovie 把 movie.deleted_at 回灌到 movie_search。
// 全量重采的读模型是从采集结果重建的(见 ShadowBegin/ShadowCommit), 新表里 deleted_at 全是 0,
// 若不回灌, 已删影片会集体回到列表/检索里。JOIN 更新, 只写真正有差异的行。
func (r *searchRepo) SyncDeletedFromMovie(ctx context.Context) error {
	return syncDeletedFrom(dbFrom(ctx, r.db), "movie_search")
}

// syncDeletedFrom 把主表的软删态回灌到指定读模型表。
// table 只由本包内的字面量传入, 不接受外部输入拼接, 无注入面。
func syncDeletedFrom(db *gorm.DB, table string) error {
	return db.Exec(
		"UPDATE " + table + " s JOIN movie m ON s.mid = m.mid " +
			"SET s.deleted_at = m.deleted_at WHERE s.deleted_at <> m.deleted_at",
	).Error
}

// ---- 全量重采无空窗影子表 ----

func (r *searchRepo) ShadowBegin(ctx context.Context) error {
	db := dbFrom(ctx, r.db)
	if err := db.Exec("DROP TABLE IF EXISTS movie_search_next").Error; err != nil {
		return err
	}
	return db.Exec("CREATE TABLE movie_search_next LIKE movie_search").Error
}

func (r *searchRepo) ShadowWrite(ctx context.Context, list []entity.MovieSearch) error {
	if len(list) == 0 {
		return nil
	}
	now := time.Now()
	orig := make([][2]string, len(list))
	for i := range list {
		fillHotScoreSearch(&list[i], now)
		orig[i] = [2]string{list[i].Cover, list[i].Backdrop}
		list[i].Cover = bloburl.ToKey(list[i].Cover)
		list[i].Backdrop = bloburl.ToKey(list[i].Backdrop)
	}
	err := dbFrom(ctx, r.db).Table("movie_search_next").CreateInBatches(list, 200).Error
	for i := range list {
		list[i].Cover, list[i].Backdrop = orig[i][0], orig[i][1]
	}
	return err
}

// ShadowCommit 交换影子表, 让全量重采"无空窗"。
//
// 顺序是关键: **先**把软删态回灌进影子表, 再 RENAME 交换 —— 交换那一刻新表就已经是对的,
// 不存在"表已换、删除态还没补上"的窗口。旧实现是换表 + DROP 旧表之后才回灌, 那一步一旦失败
// 就回不去了(表已交换无法回滚): 已删影片会短暂出现在公开列表, 同时整轮采集被标成 error。
func (r *searchRepo) ShadowCommit(ctx context.Context) error {
	db := dbFrom(ctx, r.db)
	if err := syncDeletedFrom(db, "movie_search_next"); err != nil {
		return err
	}
	// 横图与删除态同理: 影子表由采集结果重建, backdrop 全是空, 换表前从 movie 回灌,
	// 否则一次全量重采就会把已回填的横图集体清掉。
	if err := db.Exec("UPDATE movie_search_next ns JOIN movie m ON m.mid = ns.mid " +
		"SET ns.backdrop = m.backdrop WHERE m.backdrop != ''").Error; err != nil {
		return err
	}
	// 榜单热度列同上。影子表里 hot_score 是**兜底分**(写入时按年份/在播/口碑算出来的, 见
	// fillHotScoreSearch), 但榜位(hot_rank / hot_rank_at / hot_board)与含榜位分的合成分只有
	// movie 表知道 —— 不回灌就等于"每跑一次全量, 全站榜位归零"。同样必须在 RENAME 之前完成。
	if err := db.Exec("UPDATE movie_search_next ns JOIN movie m ON m.mid = ns.mid " +
		"SET ns.hot_rank = m.hot_rank, ns.hot_rank_at = m.hot_rank_at, " +
		"ns.hot_board = m.hot_board, ns.hot_score = m.hot_score, ns.db_id_src = m.db_id_src " +
		"WHERE m.hot_score > 0 OR m.db_id_src > 0").Error; err != nil {
		return err
	}
	// 年份/上映日期同理(2026-11-07 审查修复): 影子表按源站数据重建, ShadowWrite 的纯 INSERT
	// 不经 upsert 钳制, 源站脏年份(2030/9999)会在全量重采后原样回到读模型; 而 movie 表走
	// BatchUpsert 有钳制、且承载人工按豆瓣修正的权威值 —— 读模型以 movie 为准回灌, 两表不分叉。
	if err := db.Exec("UPDATE movie_search_next ns JOIN movie m ON m.mid = ns.mid " +
		"SET ns.year = m.year, ns.pub_date = m.pub_date WHERE m.year > 0").Error; err != nil {
		return err
	}
	if err := db.Exec("RENAME TABLE movie_search TO movie_search_old, movie_search_next TO movie_search").Error; err != nil {
		return err
	}
	// 旧表只剩清理职责: 新表已是权威且已回灌, 这一步删不掉不影响一致性 —— 只告警, 不把
	// 已经成功的换表标成失败(否则整轮采集白跑)。
	if err := db.Exec("DROP TABLE IF EXISTS movie_search_old").Error; err != nil {
		log.Printf("search_repo: 清理 movie_search_old 失败(读模型已就绪, 不影响一致性): %v", err)
	}
	return nil
}

func (r *searchRepo) Truncate(ctx context.Context) error {
	db := dbFrom(ctx, r.db)
	db.Exec("DROP TABLE IF EXISTS movie_search_next") // 清理可能残留的影子表
	return db.Exec("TRUNCATE TABLE movie_search").Error
}

// ---- 7 维筛选标签 (查询期聚合, 替代采集期 ZIncrBy) ----

func (r *searchRepo) TagOptions(ctx context.Context, pid int64) (*repository.FilterOptions, error) {
	db := dbFrom(ctx, r.db)
	opts := &repository.FilterOptions{
		Titles: map[string]string{
			"Category": "类型", "Plot": "剧情", "Area": "地区", "Language": "语言",
			"Year": "年份", "Initial": "首字母", "Sort": "排序",
		},
		Tags:     map[string][]repository.TagOption{},
		SortList: []string{"Category", "Plot", "Area", "Language", "Year", "Sort"},
	}

	// Category: 该 pid 下展示中的子分类 (来自 category 表)
	type catRow struct {
		Id   int64
		Name string
	}
	var cats []catRow
	if err := db.Table("category").Select("id, name").
		Where("pid = ? AND `show` = 1", pid).Order("sort ASC, id ASC").Scan(&cats).Error; err != nil {
		return nil, err
	}
	cat := make([]repository.TagOption, 0, len(cats))
	for _, c := range cats {
		cat = append(cat, repository.TagOption{Name: c.Name, Value: strconv.FormatInt(c.Id, 10)})
	}
	opts.Tags["Category"] = cat

	// Plot: class_tag 组合去重后在内存拆分累加, 取 top10
	type cntRow struct {
		V string
		C int64
	}
	var combos []cntRow
	if err := r.excludeHidden(ctx, applyDeleted(db.Model(&entity.MovieSearch{}), repository.DeletedExclude)).
		Select("class_tag AS v, COUNT(*) AS c").
		Where("pid = ? AND class_tag <> ''", pid).Group("class_tag").Scan(&combos).Error; err != nil {
		return nil, err
	}
	plotCnt := map[string]int64{}
	for _, row := range combos {
		for _, tag := range splitTags(row.V) {
			plotCnt[tag] += row.C
		}
	}
	opts.Tags["Plot"] = fallbackLast(topByCount(plotCnt, 10))

	// Area / Language: GROUP BY 取高频
	opts.Tags["Area"] = fallbackLast(r.groupTop(ctx, db, pid, "area", 11))
	opts.Tags["Language"] = fallbackLast(r.groupTop(ctx, db, pid, "language", 6))

	// Year: 存在的年份倒序。屏蔽未来年份脏数据 —— 最多允许到"明年"(跨年档新片可能标次年),
	// 后年及以后(> 今年+1)不展示(线上曾出现 2028/2030 的误值)。
	maxYear := time.Now().In(cstZone).Year() + 1
	var years []int
	if err := r.excludeHidden(ctx, applyDeleted(db.Model(&entity.MovieSearch{}), repository.DeletedExclude)).
		Where("pid = ? AND year > 0 AND year <= ?", pid, maxYear).
		Distinct().Order("year DESC").Limit(12).Pluck("year", &years).Error; err != nil {
		return nil, err
	}
	yearOpts := make([]repository.TagOption, 0, len(years))
	for _, y := range years {
		s := strconv.Itoa(y)
		yearOpts = append(yearOpts, repository.TagOption{Name: s, Value: s})
	}
	opts.Tags["Year"] = yearOpts

	// Initial: 静态 A-Z
	initial := make([]repository.TagOption, 0, 26)
	for c := 'A'; c <= 'Z'; c++ {
		initial = append(initial, repository.TagOption{Name: string(c), Value: string(c)})
	}
	opts.Tags["Initial"] = initial

	// Sort: 静态。value 与 orderForSpec 的键一一对应(web / Android TV 都从本接口取值, 不硬编码文案)。
	// "最新上映"曾是 release_stamp(= 源站录入时间, 受 2023 老片补录污染) —— 已换成 year + pub_date。
	// 顺序(2026-11-07 用户拍板): 最近更新是"收录时间"不具参考价值, 沉到列表末尾。
	opts.Tags["Sort"] = []repository.TagOption{
		{Name: "热度优先", Value: "hot"},
		{Name: "评分优先", Value: "score"},
		{Name: "最新上线", Value: "latest"},
		{Name: "最近更新", Value: "update_stamp"},
	}
	return opts, nil
}

// fallbackLast 把"其它/其他"这类兜底选项移到列表末尾(其余相对顺序不变)。
// 数据驱动维度(地区/语言/剧情)按出现频次排序时, "其它"作为真实值会混在中间;
// 语义上它是兜底/未分类项, 应固定在最后(线上 Area/Language 曾出现"其它"排第 3 位)。
func fallbackLast(opts []repository.TagOption) []repository.TagOption {
	head := make([]repository.TagOption, 0, len(opts))
	var tail []repository.TagOption
	for _, o := range opts {
		if o.Name == "其它" || o.Name == "其他" {
			tail = append(tail, o)
		} else {
			head = append(head, o)
		}
	}
	if len(tail) == 0 {
		return opts
	}
	return append(head, tail...)
}

func (r *searchRepo) groupTop(ctx context.Context, db *gorm.DB, pid int64, col string, limit int) []repository.TagOption {
	type cntRow struct {
		V string
		C int64
	}
	var rows []cntRow
	r.excludeHidden(ctx, applyDeleted(db.Model(&entity.MovieSearch{}), repository.DeletedExclude)).
		Select(col+" AS v, COUNT(*) AS c").
		Where("pid = ? AND "+col+" <> ''", pid).Group(col).Order("c DESC").Limit(limit).Scan(&rows)
	out := make([]repository.TagOption, 0, len(rows))
	for _, row := range rows {
		out = append(out, repository.TagOption{Name: row.V, Value: row.V})
	}
	return out
}

// splitTags 把 class_tag 按 , / ， 、 拆成标签列表。
func splitTags(s string) []string {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	repl := strings.NewReplacer("/", ",", "，", ",", "、", ",")
	parts := strings.Split(repl.Replace(s), ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

func topByCount(m map[string]int64, n int) []repository.TagOption {
	type kv struct {
		k string
		v int64
	}
	arr := make([]kv, 0, len(m))
	for k, v := range m {
		arr = append(arr, kv{k, v})
	}
	sort.Slice(arr, func(i, j int) bool {
		if arr[i].v != arr[j].v {
			return arr[i].v > arr[j].v
		}
		return arr[i].k < arr[j].k
	})
	if len(arr) > n {
		arr = arr[:n]
	}
	out := make([]repository.TagOption, 0, len(arr))
	for _, e := range arr {
		out = append(out, repository.TagOption{Name: e.k, Value: e.k})
	}
	return out
}

// ---- 热榜页 / 热榜快照 / 轮播候选 (2026-10-23, 见 docs/热榜页面与轮播候选方案) ----

// hotBoardTCExpr SQL 侧枪版判定, 与 domain.IsLowQualityTelesync 同口径:
// 中文"枪版/抢先"走 LIKE, 英文 TC/HDTC/TS/CAM/CAMRIP 走 ASCII 词边界。
// ⚠️ 边界必须用 [^0-9A-Za-z_] 而非 [^[:alnum:]]: 实测 MySQL 8(ICU)的 [[:alnum:]]
// 会把中文算作字母数字, 导致 "TC高清"/"高清TC" 这种中英紧贴场景漏判;
// ASCII 集合与 Go 侧 \b(\w=[0-9A-Za-z_]) 严格等价(domain/quality_test 有锁定测试)。
// 仅用于热榜/轮播的**动态排序**, 不改动落库 hot_score(那会影响全站排序)。
const hotBoardTCExpr = "(CASE WHEN m.remarks REGEXP '(^|[^0-9A-Za-z_])(HDTC|CAMRIP|CAM|TC|TS)([^0-9A-Za-z_]|$)' OR m.remarks LIKE '%枪版%' OR m.remarks LIKE '%抢先%' THEN 1 ELSE 0 END)"

// HotBoardMembers 热榜快照成员 JOIN 影片读模型(每日候选派生用)。
// 剔除软删与隐藏分类; 同一部片命中多个榜会保留多行(候选派生据此算多榜回血)。
func (r *searchRepo) HotBoardMembers(ctx context.Context) ([]repository.HotBoardMember, error) {
	var out []repository.HotBoardMember
	q := r.excludeHidden(ctx, dbFrom(ctx, r.db).
		Table("hot_board_item h").
		Select("m.*, h.board AS sb_board, h.`rank` AS sb_rank").
		Joins("JOIN movie_search m ON m.mid = h.mid")).
		Where("m.deleted_at = 0")
	err := q.Order("h.board ASC, h.`rank` ASC").Find(&out).Error
	return out, err
}

// HotBoardPage 热榜页分页。
//
//	board 空: 全榜视图, 查 movie_search(hot_rank>0, 无 JOIN), LEFT JOIN 榜数子查询做"枪版动态降级 + 多榜回血";
//	board 指定: 单榜视图, JOIN hot_board_item, 默认按该榜位次(枪版片位次后移 HotBoardTCRankDrop)。
func (r *searchRepo) HotBoardPage(ctx context.Context, board string, spec repository.FilterSpec, sort string, page repository.Page) ([]repository.HotBoardMember, int64, error) {
	var q *gorm.DB
	if board = strings.TrimSpace(board); board != "" {
		q = dbFrom(ctx, r.db).
			Table("hot_board_item h").
			Select("m.*, h.board AS sb_board, h.`rank` AS sb_rank").
			Joins("JOIN movie_search m ON m.mid = h.mid").
			Where("h.board = ? AND m.deleted_at = 0 AND m.hot_rank > 0", board)
	} else {
		q = dbFrom(ctx, r.db).
			Table("movie_search m").
			Select("m.*, m.hot_board AS sb_board, m.hot_rank AS sb_rank").
			Where("m.deleted_at = 0 AND m.hot_rank > 0").
			// 每片对应子查询一行(1:1), 不放大行数, 只为全榜排序拿到命中榜数。
			Joins("LEFT JOIN (SELECT mid, COUNT(*) AS bc FROM hot_board_item GROUP BY mid) b ON b.mid = m.mid")
	}
	q = r.excludeHidden(ctx, q)
	if spec.Pid > 0 {
		// 一级分类口径与 Filter/TopByPidSorted 一致: pid=X(子分类影片) OR cid=X(直挂影片,
		// 采集源 maccms type_id_1=0 的写法里 pid=0 只有 cid=X —— 只按 pid 查会整类漏光,
		// 表现为「分类筛选(如短剧/AI漫剧)显示无数据」。
		q = q.Where("(m.pid = ? OR m.cid = ?)", spec.Pid, spec.Pid)
	}
	if spec.Year > 0 {
		q = q.Where("m.year = ?", spec.Year)
	}
	if spec.Area != "" {
		q = q.Where("m.area = ?", spec.Area)
	}
	if spec.Language != "" {
		q = q.Where("m.language = ?", spec.Language)
	}

	var total int64
	if err := q.Count(&total).Error; err != nil {
		return nil, 0, err
	}
	var out []repository.HotBoardMember
	if err := q.Order(hotBoardOrder(board, sort)).
		Limit(page.Limit()).Offset(page.Offset()).Find(&out).Error; err != nil {
		return nil, 0, err
	}
	return out, total, nil
}

// hotBoardOrder 热榜排序键。
//
//	单榜: rank(默认, 枪版位次+1) / hot / score / latest;
//	全榜: hot(默认, 枪版动态降一个步长、多榜回血) / score / latest; "rank"在全榜无效回落 hot。
func hotBoardOrder(board, sort string) string {
	switch sort {
	case "score":
		return "m.db_score DESC, m.year DESC, m.mid DESC"
	case "latest":
		// 与 orderLatestSQL 同口径(2026-11-07 审查修复): 热榜页的「最新上线」同样不得被
		// 源站脏年份(2030/9999)霸榜 —— 此前只钳了分类/筛选页, 漏了这条独立实现。
		maxYear := maxValidYear()
		return fmt.Sprintf(
			"IF(m.year > %d, 0, m.year) DESC, IF(m.year > %d, '', m.pub_date) DESC, m.update_stamp DESC, m.mid DESC",
			maxYear, maxYear)
	case "hot":
		return "m.hot_score DESC, m.year DESC, m.update_stamp DESC, m.mid DESC"
	}
	if board != "" {
		// 单榜默认: 该榜位次; 枪版片有效位次后移。
		return "(h.`rank` + " + hotBoardTCExpr + "*" + strconv.Itoa(domain.HotBoardTCRankDrop) + ") ASC, m.mid ASC"
	}
	// 全榜默认: 枪版片动态减一个步长, 多榜命中回血(仅对枪版片); 非枪版片分数不变。
	adjusted := "m.hot_score - " + hotBoardTCExpr + "*" + strconv.Itoa(domain.HotBoardTCStepDrop) +
		" + " + hotBoardTCExpr + "*LEAST(GREATEST(COALESCE(b.bc,1)-1,0)*" + strconv.Itoa(domain.HotBoardTCMultiBoardBonus) +
		"," + strconv.Itoa(domain.HotBoardTCMultiBoardCap) + ")"
	return adjusted + " DESC, m.year DESC, m.update_stamp DESC, m.mid DESC"
}

// HotBoardCandidates 读取每日算好的轮播候选(按 weight_pos 升序)。
// 读时轻量校验: JOIN movie_search, 当场剔除已删/归入隐藏分类的候选项(快照滞后窗口内不漏出)。
func (r *searchRepo) HotBoardCandidates(ctx context.Context) ([]repository.HotBoardCandidate, error) {
	var out []repository.HotBoardCandidate
	q := r.excludeHidden(ctx, dbFrom(ctx, r.db).
		Table("hot_board_candidate c").
		Select("c.weight_pos, c.board, c.`rank`, c.mid, c.score, c.guaranteed, c.refresh_at").
		Joins("JOIN movie_search m ON m.mid = c.mid")).
		Where("m.deleted_at = 0")
	err := q.Order("c.weight_pos ASC").Find(&out).Error
	return out, err
}

// HotBoardFilterFacets 热榜筛选维度(聚合范围为当前在榜影片 hot_rank>0)。
// 榜单维度由 service 用 douban.Collections 拼装, 这里只聚合年份/地区/语言。
func (r *searchRepo) HotBoardFilterFacets(ctx context.Context) (*repository.HotBoardFilterFacets, error) {
	base := func() *gorm.DB {
		return r.excludeHidden(ctx, applyDeleted(dbFrom(ctx, r.db).
			Model(&entity.MovieSearch{}), repository.DeletedExclude)).
			Where("hot_rank > 0")
	}
	maxYear := time.Now().In(cstZone).Year() + 1
	var years []int
	if err := base().Where("year > 0 AND year <= ?", maxYear).
		Distinct().Order("year DESC").Limit(12).Pluck("year", &years).Error; err != nil {
		return nil, err
	}
	collect := func(col string, limit int) ([]string, error) {
		type cntRow struct {
			V string
			C int64
		}
		var rows []cntRow
		if err := base().Select(col + " AS v, COUNT(*) AS c").
			Where(col + " <> ''").Group(col).Order("c DESC").Limit(limit).Scan(&rows).Error; err != nil {
			return nil, err
		}
		opts := make([]repository.TagOption, 0, len(rows))
		for _, x := range rows {
			opts = append(opts, repository.TagOption{Name: x.V, Value: x.V})
		}
		opts = fallbackLast(opts)
		out := make([]string, 0, len(opts))
		for _, o := range opts {
			out = append(out, o.Value)
		}
		return out, nil
	}
	areas, err := collect("area", 11)
	if err != nil {
		return nil, err
	}
	langs, err := collect("language", 8)
	if err != nil {
		return nil, err
	}
	// 分类维度: 在榜影片里真实存在的分类 id(pid 与 cid 并集, 与 HotBoardPage 的
	// (pid=? OR cid=?) 口径一致) —— 前端据此剔除「选了必然空」的分类(空分类/不在豆瓣榜的类)。
	// 一次扫取 (pid, cid) 两列在内存里并集: 底集无 hot_rank 索引, 分两条 DISTINCT 会各扫
	// 一遑 movie_search(实测各 ~220ms), 合并成一次只扫一遑。
	var pairs []struct {
		Pid int64
		Cid int64
	}
	if err := base().Select("pid, cid").Where("pid > 0 OR cid > 0").Find(&pairs).Error; err != nil {
		return nil, err
	}
	pidSet := map[int64]struct{}{}
	for _, p := range pairs {
		if p.Pid > 0 {
			pidSet[p.Pid] = struct{}{}
		}
		if p.Cid > 0 {
			pidSet[p.Cid] = struct{}{}
		}
	}
	pids := make([]int64, 0, len(pidSet))
	for id := range pidSet {
		pids = append(pids, id)
	}
	sort.Slice(pids, func(i, j int) bool { return pids[i] < pids[j] })
	return &repository.HotBoardFilterFacets{Years: years, Areas: areas, Languages: langs, Pids: pids}, nil
}
