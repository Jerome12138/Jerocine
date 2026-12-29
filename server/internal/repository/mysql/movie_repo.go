package mysql

import (
	"context"
	"errors"
	"log"
	"strings"
	"time"
	"unicode"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"

	"server/internal/bloburl"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

type movieRepo struct{ db *gorm.DB }

// NewMovieRepository 构造影片详情主表仓储。
func NewMovieRepository(db *gorm.DB) repository.MovieRepository { return &movieRepo{db: db} }

// movieUpsertCols 采集回写时参与 ON DUPLICATE KEY UPDATE 的列。分两类处置:
//
//	B 类 条件更新 —— db_id / db_score / year / pub_date / hot_score(见 base.go 的 conditionalUpsert):
//	  前四列源站与本地都会写, 本地只在源站给不出时才补, 冲突时按 IF(VALUES(x) 有效, ...) 取舍,
//	  保证"新采集为空/0 不覆盖已有值"; hot_score 是本地派生列, 按 IF(hot_rank = 0, ...) 让榜外片
//	  的兜底分随内容变化自动刷新, 同时保住在榜片的合成分(含榜位分)。
//	其余 常规覆盖 `col = VALUES(col)` —— name / cover / remarks 这类纯内容列以源站为权威。
//
// 另有 A 类列完全排除在更新集之外, 见 movieUpsertExclude:
//   - mid:        主键, 冲突判定依据, 本就不该出现在更新集里;
//   - created_at: 首次入库时间, 重采不应把它刷成现在(否则"今日新增"会虚高);
//   - deleted_at: 软删标记, 若跟着更新, 源站把已删影片再推一次就会自动复活;
//   - backdrop:   TMDB 横图由后台 worker 下载回填, 源站没有该数据, 跟着更新只会把已回填的抹成空;
//   - tmdb_id / tmdb_kind: 横图回填命中的 TMDB 身份(000083), 同 backdrop —— 源站没有该数据, 不随采集覆盖;
//   - hot_rank / hot_rank_at / hot_board / db_id_src:
//     豆瓣榜单计算 / 回填列, 源站完全没有对应数据, 跟着更新会把算好的榜位抹成 0。
//
// 清单与 entity.Movie 的同步由 TestMovieUpsertColsCoverEntity 反射校验, 漏改会直接测试失败。
var movieUpsertCols = []string{
	"cid", "pid", "name", "sub_title", "c_name", "en_name", "initial", "class_tag",
	"area", "language", "year", "pub_date", "actor", "director", "writer", "content",
	"db_id", "db_score", "hits", "hot_score", "state", "remarks", "cover",
	"play_from", "down_from", "release_stamp", "update_stamp", "updated_at",
}

// movieUpsertExclude 内容列之外的例外列(A 类, 各列理由见 movieUpsertCols 注释)。
var movieUpsertExclude = map[string]bool{
	"mid": true, "created_at": true, "deleted_at": true, "backdrop": true,
	"tmdb_id": true, "tmdb_kind": true,
	"hot_rank": true, "hot_rank_at": true, "hot_board": true, "db_id_src": true,
}

// movieUpsertClause 冲突时按内容列更新(常规列 VALUES(col) + B 类条件表达式)。
func movieUpsertClause() clause.OnConflict {
	return clause.OnConflict{
		Columns:   []clause.Column{{Name: "mid"}},
		DoUpdates: upsertAssignments(movieUpsertCols, true),
	}
}

func (r *movieRepo) GetByMid(ctx context.Context, mid int64) (*entity.Movie, error) {
	return r.getByMid(ctx, mid, false)
}

// actorNameSeparators 源站 actor 串的人名分隔符全集: 半/全角逗号为主, 偶见顿号/斜杠/分号/空白。
// 与 web 详情页 takeNames 的切分集(含 \s 与 ;；)保持同一超集 —— 两端不对齐时会出现
// 「详情页渲染成两个可点名字、后端等值匹配必失败」的空页(2026-11-07 审查修复)。
const actorNameSeparators = ",，、/;； \t　"

// splitActorNames 把 actor 串按分隔符切开并去空白。
// 空白也作分隔符: 源站存在"成龙 李连杰"形态; 英文名含空格的极少数行会在两端同样被切开
// (web 渲染与后端匹配一致降级, 不出现单侧空页)。
func splitActorNames(raw string) []string {
	return strings.FieldsFunc(raw, func(r rune) bool {
		return strings.ContainsRune(actorNameSeparators, r) || unicode.IsSpace(r)
	})
}

// MidsByActor 按演员名精确归集影片 mid(演员影片列表页)。
// LIKE 粗筛命中覆盖索引外的 actor 列后 Go 侧做等值成员匹配(全表 ~16 万行,
// 一次 LIKE 扫描毫秒级); 排序与公开列表口径一致(hot_score → hits → mid)。
// 隐藏分类(film_visible=false)排除 —— 搜索/相关推荐都不得成为隐藏片的漏出通道,
// 演员归集同理(2026-11-07 审查修复, 与 searchRepo.excludeHidden 同一实现)。
func (r *movieRepo) MidsByActor(ctx context.Context, name string) ([]int64, error) {
	name = strings.TrimSpace(name)
	if name == "" {
		return nil, nil
	}
	var rows []struct {
		Mid   int64
		Actor string
	}
	q := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select("mid, actor").
		Where("deleted_at = 0 AND actor <> '' AND actor LIKE ?", "%"+name+"%")
	if pids, cids := hiddenCatPairs(ctx, r.db); pids != nil || cids != nil {
		if len(pids) > 0 {
			q = q.Where("pid NOT IN ?", pids)
		}
		if len(cids) > 0 {
			q = q.Where("cid NOT IN ?", cids)
		}
	}
	if err := q.Order("hot_score DESC, hits DESC, mid DESC").
		Scan(&rows).Error; err != nil {
		return nil, err
	}
	out := make([]int64, 0, len(rows))
	for _, x := range rows {
		for _, part := range splitActorNames(x.Actor) {
			if strings.TrimSpace(part) == name {
				out = append(out, x.Mid)
				break
			}
		}
	}
	return out, nil
}

// DbIdsByMids 批量取豆瓣 subject id —— 源数列统计要与详情装配同键集
// (hash(片名) ∪ hash(dbId), 见 assembleSources), movie_search 读模型无 db_id 列。
func (r *movieRepo) DbIdsByMids(ctx context.Context, mids []int64) (map[int64]int64, error) {
	out := make(map[int64]int64, len(mids))
	if len(mids) == 0 {
		return out, nil
	}
	var rows []struct {
		Mid  int64
		DbId int64
	}
	if err := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select("mid, db_id").
		Where("mid IN ? AND db_id > 0", mids).
		Scan(&rows).Error; err != nil {
		return nil, err
	}
	for _, x := range rows {
		out[x.Mid] = x.DbId
	}
	return out, nil
}

func (r *movieRepo) GetByMidIncludingDeleted(ctx context.Context, mid int64) (*entity.Movie, error) {
	return r.getByMid(ctx, mid, true)
}

// getByMid 读单部影片; includeDeleted=false 时把已软删的当作不存在(公开读路径)。
func (r *movieRepo) getByMid(ctx context.Context, mid int64, includeDeleted bool) (*entity.Movie, error) {
	q := dbFrom(ctx, r.db).Where("mid = ?", mid)
	if !includeDeleted {
		q = q.Where("deleted_at = 0")
	}
	var m entity.Movie
	err := q.First(&m).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, domain.ErrMovieNotFound
	}
	if err != nil {
		return nil, err
	}
	return &m, nil
}

func (r *movieRepo) Upsert(ctx context.Context, m *entity.Movie) error {
	m.DbScore = domain.NormalizeDbScore(m.DbScore) // 越界评分(如 99.9)按无分落库
	fillHotScore(m, time.Now())
	// 落库存裸 key(见 internal/bloburl), 写完还原为 URL 视角, 调用方实体不变。
	cover, backdrop := m.Cover, m.Backdrop
	m.Cover, m.Backdrop = bloburl.ToKey(cover), bloburl.ToKey(backdrop)
	err := dbFrom(ctx, r.db).Clauses(movieUpsertClause()).Create(m).Error
	m.Cover, m.Backdrop = cover, backdrop
	if err != nil {
		return err
	}
	// 影子表只由重建/热榜双写更新；采集 upsert 改了 db_id/db_score 时必须补一次，
	// 否则首页（读 movie_search）无评分、详情页（读 movie）有 —— 2026-11-25 线上问题。
	// 尽力而为：派生表同步失败只记日志，不能把采集任务判失败（下次重建/同步会自愈）。
	if serr := syncShadowDbMeta(dbFrom(ctx, r.db), []int64{m.Mid}); serr != nil {
		log.Printf("[movie] 同步影子表 db 元信息失败(mid=%d): %v", m.Mid, serr)
	}
	return nil
}

func (r *movieRepo) BatchUpsert(ctx context.Context, list []entity.Movie) error {
	if len(list) == 0 {
		return nil
	}
	now := time.Now()
	orig := make([][2]string, len(list))
	for i := range list {
		list[i].DbScore = domain.NormalizeDbScore(list[i].DbScore) // 同上
		fillHotScore(&list[i], now)
		orig[i] = [2]string{list[i].Cover, list[i].Backdrop}
		list[i].Cover = bloburl.ToKey(list[i].Cover)
		list[i].Backdrop = bloburl.ToKey(list[i].Backdrop)
	}
	err := dbFrom(ctx, r.db).Clauses(movieUpsertClause()).CreateInBatches(list, 200).Error
	for i := range list {
		list[i].Cover, list[i].Backdrop = orig[i][0], orig[i][1]
	}
	if err != nil {
		return err
	}
	mids := make([]int64, 0, len(list))
	for i := range list {
		mids = append(mids, list[i].Mid)
	}
	// 同上：派生表同步失败不阻断采集
	if serr := syncShadowDbMeta(dbFrom(ctx, r.db), mids); serr != nil {
		log.Printf("[movie] 批量同步影子表 db 元信息失败(%d 条): %v", len(mids), serr)
	}
	return nil
}

// UpdateDbScore 只更新评分（movie + movie_search 同事务）。
func (r *movieRepo) UpdateDbScore(ctx context.Context, mid int64, dbScore float64) error {
	if mid <= 0 || dbScore <= 0 {
		return nil
	}
	return dbFrom(ctx, r.db).Transaction(func(tx *gorm.DB) error {
		if err := tx.Model(&entity.Movie{}).Where("mid = ?", mid).
			UpdateColumns(map[string]any{"db_score": dbScore}).Error; err != nil {
			return err
		}
		return tx.Model(&entity.MovieSearch{}).Where("mid = ?", mid).
			UpdateColumns(map[string]any{"db_score": dbScore}).Error
	})
}

// syncShadowDbMeta 把 movie（真相源）的 db_score / db_id_src 同步到 movie_search。
// 只更新不一致的行，按主键 join，代价与批次大小成正比。
//
// ⚠ movie_search **没有 db_id 列**（db_id 只在真相源 movie，见 ApplyHot 注释）；
// 早期版本这里写了 `SET s.db_id = m.db_id` → 每次采集 upsert 后同步都 1054 报错
// （只记日志，静默失败），首页读 movie_search 的评分因此一直停留在旧值。
func syncShadowDbMeta(db *gorm.DB, mids []int64) error {
	if len(mids) == 0 {
		return nil
	}
	return db.Exec(
		"UPDATE movie_search s JOIN movie m ON m.mid = s.mid "+
			"SET s.db_score = m.db_score, s.db_id_src = m.db_id_src "+
			"WHERE m.mid IN ? AND (s.db_score <> m.db_score OR s.db_id_src <> m.db_id_src)",
		mids).Error
}

// SetDouban 手工写入豆瓣 id/评分（movie + movie_search 同事务）。
// db_id 只写 movie（影子表无此列）；movie_search 只同步 db_score / db_id_src。
func (r *movieRepo) SetDouban(ctx context.Context, mid int64, dbId int64, dbScore float64) error {
	return dbFrom(ctx, r.db).Transaction(func(tx *gorm.DB) error {
		mv := map[string]any{"db_id": dbId, "db_id_src": int8(entity.DbIdSrcManual)}
		if dbScore > 0 {
			mv["db_score"] = dbScore
		}
		if err := tx.Model(&entity.Movie{}).Where("mid = ?", mid).UpdateColumns(mv).Error; err != nil {
			return err
		}
		// 注：movie_search 没有 db_id 列（写了会 1054 → 事务回滚、接口报错），只同步评分与来源标记。
		sv := map[string]any{"db_id_src": int8(entity.DbIdSrcManual)}
		if dbScore > 0 {
			sv["db_score"] = dbScore
		}
		return tx.Model(&entity.MovieSearch{}).Where("mid = ?", mid).UpdateColumns(sv).Error
	})
}

func (r *movieRepo) Delete(ctx context.Context, mid int64) error {
	return dbFrom(ctx, r.db).Where("mid = ?", mid).Delete(&entity.Movie{}).Error
}

func (r *movieRepo) SoftDelete(ctx context.Context, mid, deletedAt int64) error {
	if deletedAt <= 0 {
		deletedAt = nowMilli()
	}
	return dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("mid = ?", mid).
		Update("deleted_at", deletedAt).Error
}

func (r *movieRepo) Restore(ctx context.Context, mid int64) error {
	return dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("mid = ?", mid).
		Update("deleted_at", 0).Error
}

func (r *movieRepo) Truncate(ctx context.Context) error {
	return dbFrom(ctx, r.db).Exec("TRUNCATE TABLE movie").Error
}

// ListMissingBackdropsByMids 取指定影片中尚未回填横图的行(未软删、非空片名、backdrop 为空)。
// 入参是首页轮播集合(配置 banner 关联片 + 兜底 hot/latest), 范围刻意收窄 —— 不做全库回填。
func (r *movieRepo) ListMissingBackdropsByMids(ctx context.Context, mids []int64) ([]entity.Movie, error) {
	if len(mids) == 0 {
		return nil, nil
	}
	var list []entity.Movie
	err := dbFrom(ctx, r.db).
		Where("mid IN ? AND deleted_at = 0 AND name != '' AND backdrop = ''", mids).
		Order("mid ASC").
		Find(&list).Error
	return list, err
}

// UpdateBackdrop 回填横图(全量写, url 可为 MissMark 哨兵)。返回是否确有行被更新。
func (r *movieRepo) UpdateBackdrop(ctx context.Context, mid int64, url string) (bool, error) {
	res := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("mid = ?", mid).
		Update("backdrop", bloburl.ToKey(url)) // 列级更新旁路 hook, 显式剥成裸 key
	return res.RowsAffected > 0, res.Error
}

// UpdateTmdb 记录影片的 TMDB 身份(横图回填命中时写入; kind = movie / tv)。
func (r *movieRepo) UpdateTmdb(ctx context.Context, mid, tmdbID int64, kind string) error {
	return dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("mid = ?", mid).
		Updates(map[string]any{"tmdb_id": tmdbID, "tmdb_kind": kind}).Error
}

// ---- 榜单热度(见 ports.go 的说明) ----

// hotCandidateCols 候选行只取匹配与算分需要的列, 不拉 content / play_from 这类大字段。
// area 用于地区权重(2026-10-23 起进入全站 hot_score 与轮播候选分)。
const hotCandidateCols = "mid, db_id, name, area, year, remarks, actor, director, db_score"

func (r *movieRepo) HotCandidatesByDbIds(ctx context.Context, dbIds []int64) ([]repository.HotCandidate, error) {
	if len(dbIds) == 0 {
		return nil, nil
	}
	var out []repository.HotCandidate
	err := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select(hotCandidateCols).
		Where("db_id IN ? AND deleted_at = 0", dbIds).
		Scan(&out).Error
	return out, err
}

// HotCandidatesByKeyword 用 ngram 全文索引取候选(自然语言模式: 片名里的 + - " 等字符不会被
// 当成布尔操作符, 源站片名的标点很野)。只是候选 —— 归一化片名比对与三重门在 service 层。
func (r *movieRepo) HotCandidatesByKeyword(ctx context.Context, keyword string, limit int) ([]repository.HotCandidate, error) {
	keyword = strings.TrimSpace(keyword)
	if keyword == "" {
		return nil, nil
	}
	if limit <= 0 {
		limit = 30
	}
	var out []repository.HotCandidate
	err := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select(hotCandidateCols).
		Where("deleted_at = 0 AND MATCH(name, sub_title) AGAINST (? IN NATURAL LANGUAGE MODE)", keyword).
		Limit(limit).Scan(&out).Error
	return out, err
}

func (r *movieRepo) ListHotBoard(ctx context.Context) ([]repository.HotCandidate, error) {
	var out []repository.HotCandidate
	err := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select(hotCandidateCols + ", hot_rank, hot_rank_at").
		Where("hot_rank > 0").
		Scan(&out).Error
	return out, err
}

// ApplyHot 写入榜单热度, 事务内双写 movie 与 movie_search。
//
// 用 UpdateColumns 而非 Updates: 前者不碰 updated_at —— 热度是本地算出来的派生列,
// 影片内容并没有变, 不应因此把 updated_at 刷新(那会让"最近更新"语义失真)。
// 注: movie_search 无 db_id 列, 回填只落在 movie。
func (r *movieRepo) ApplyHot(ctx context.Context, rows []repository.HotRow) (int, error) {
	if len(rows) == 0 {
		return 0, nil
	}
	db := dbFrom(ctx, r.db)
	n := 0
	err := db.Transaction(func(tx *gorm.DB) error {
		for _, row := range rows {
			if row.Mid <= 0 {
				continue
			}
			mv := map[string]any{
				"hot_rank": row.HotRank, "hot_rank_at": row.HotRankAt, "hot_score": row.HotScore,
				"hot_board": row.HotBoard, // 掉榜行随 HotRank=0 一起清空
			}
			if row.DbId > 0 {
				mv["db_id"] = row.DbId
				mv["db_id_src"] = int8(entity.DbIdSrcHot) // 标记来源, 可审计可回滚
			}
			if row.DbScore > 0 {
				mv["db_score"] = row.DbScore
			}
			res := tx.Model(&entity.Movie{}).Where("mid = ?", row.Mid).UpdateColumns(mv)
			if res.Error != nil {
				return res.Error
			}
			n += int(res.RowsAffected)

			sv := map[string]any{
				"hot_rank": row.HotRank, "hot_rank_at": row.HotRankAt, "hot_score": row.HotScore,
				"hot_board": row.HotBoard,
			}
			if row.DbScore > 0 {
				sv["db_score"] = row.DbScore
			}
			if err := tx.Model(&entity.MovieSearch{}).Where("mid = ?", row.Mid).UpdateColumns(sv).Error; err != nil {
				return err
			}
		}
		return nil
	})
	return n, err
}

// ReplaceHotBoardItems 全量替换热榜快照表 hot_board_item(事务内清空 + 批量插入)。
// 派生数据, 不做增量: 一轮刷新可信后直接整表换新。空切片等价于只清空(不保留旧数据)。
func (r *movieRepo) ReplaceHotBoardItems(ctx context.Context, items []repository.HotBoardItem, refreshAt int64) error {
	db := dbFrom(ctx, r.db)
	return db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Exec("DELETE FROM hot_board_item").Error; err != nil {
			return err
		}
		if len(items) == 0 {
			return nil
		}
		rows := make([]map[string]any, 0, len(items))
		for _, it := range items {
			rows = append(rows, map[string]any{
				"board": it.Board, "rank": it.Rank, "mid": it.Mid, "refresh_at": refreshAt,
			})
		}
		return tx.Table("hot_board_item").Create(rows).Error
	})
}

// ReplaceHotBoardCandidates 全量替换轮播候选表 hot_board_candidate(事务内清空 + 批量插入)。
func (r *movieRepo) ReplaceHotBoardCandidates(ctx context.Context, cands []repository.HotBoardCandidate, refreshAt int64) error {
	db := dbFrom(ctx, r.db)
	return db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Exec("DELETE FROM hot_board_candidate").Error; err != nil {
			return err
		}
		if len(cands) == 0 {
			return nil
		}
		rows := make([]map[string]any, 0, len(cands))
		for _, c := range cands {
			guaranteed := 0
			if c.Guaranteed {
				guaranteed = 1
			}
			rows = append(rows, map[string]any{
				"weight_pos": c.WeightPos, "board": c.Board, "rank": c.Rank, "mid": c.Mid,
				"score": c.Score, "guaranteed": guaranteed, "refresh_at": refreshAt,
			})
		}
		return tx.Table("hot_board_candidate").Create(rows).Error
	})
}

// ListYearSuspicious 取年份越界的影片（脏年候选），供 year-verify worker 逐条核实。
// 越界口径 = maxValidYear()（月份感知：仅 12 月容忍"今年+1"）；排除已软删。
func (r *movieRepo) ListYearSuspicious(ctx context.Context, limit int) ([]entity.Movie, error) {
	if limit <= 0 {
		limit = 100
	}
	var out []entity.Movie
	err := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select("mid, name, year").
		// 预告类**不强制处理 year**（用户 2026-11-25 要求）：源站以 [预告片]/[预告] 结尾的条目
		// 本就可能是"未上映"，其年份真假无业务意义，交给「最新上线」侧过滤即可。
		Where("year > ? AND deleted_at = 0 AND name NOT LIKE ?", maxValidYear(), "%[预告%").
		Order("year DESC").Limit(limit).Find(&out).Error
	return out, err
}

// SetYear 直接改写影片年份（核实成功回填 / 核实失败置 0）。
func (r *movieRepo) SetYear(ctx context.Context, mid int64, year int) error {
	return dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("mid = ?", mid).UpdateColumns(map[string]any{"year": year, "info_locked": 1}).Error
}

// CountDoubanMissing 有豆瓣 id 但没评分的影片数（补查进度展示用）。
func (r *movieRepo) CountDoubanMissing(ctx context.Context) (int64, error) {
	return r.CountDoubanMissingAfter(ctx, 0)
}

// CountDoubanMissingAfter 游标之后的欠账数：补查看这个数字才能看到"每批在推进"
// （全量口径永远把"豆瓣没开分"的片算进去，看起来一直不动）。
func (r *movieRepo) CountDoubanMissingAfter(ctx context.Context, afterMid int64) (int64, error) {
	var n int64
	q := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Where("deleted_at = 0 AND db_id > 0 AND db_score = 0")
	if afterMid > 0 {
		q = q.Where("mid > ?", afterMid)
	}
	return n, q.Count(&n).Error
}

// ListDoubanSyncTargets 近半年同步：按上线日期取近期片（pub_date 索引已实测生效：
// Backward index scan，无 filesort）。只取 mid/db_id —— 取分只需要豆瓣 id。
func (r *movieRepo) ListDoubanSyncTargets(ctx context.Context, monthFrom string, limit int) ([]repository.DoubanTarget, error) {
	if limit <= 0 || limit > 20000 {
		limit = 5000
	}
	var rows []struct{ Mid, DbId int64 }
	q := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select("mid, db_id").
		Where("deleted_at = 0 AND db_id > 0 AND pub_date <> ''")
	if monthFrom != "" {
		q = q.Where("pub_date >= ?", monthFrom)
	}
	if err := q.Order("pub_date DESC, mid DESC").Limit(limit).Find(&rows).Error; err != nil {
		return nil, err
	}
	out := make([]repository.DoubanTarget, 0, len(rows))
	for _, m := range rows {
		out = append(out, repository.DoubanTarget{Mid: m.Mid, DbId: m.DbId})
	}
	return out, nil
}

// ListDoubanBackfillTargets 欠账补查：有豆瓣 id 但没评分，按 mid 游标逐段推进。
//
// 与同步拆成两条 SQL（2026-11-27）：两者筛选与排序完全不同，挤在一个函数里会让任何
// 单索引都无法同时最优，还会被迫把 name/year 塞进 SELECT 造成回表。
// 本查询是**日频**任务：实测沿主键取 2000 条约 18ms，无需为它建索引。
func (r *movieRepo) ListDoubanBackfillTargets(ctx context.Context, afterMid int64, limit int) ([]repository.DoubanTarget, error) {
	if limit <= 0 || limit > 20000 {
		limit = 2000
	}
	var rows []struct{ Mid, DbId int64 }
	q := dbFrom(ctx, r.db).Model(&entity.Movie{}).
		Select("mid, db_id").
		Where("deleted_at = 0 AND db_id > 0 AND db_score = 0")
	if afterMid > 0 {
		q = q.Where("mid > ?", afterMid)
	}
	if err := q.Order("mid ASC").Limit(limit).Find(&rows).Error; err != nil {
		return nil, err
	}
	out := make([]repository.DoubanTarget, 0, len(rows))
	for _, m := range rows {
		out = append(out, repository.DoubanTarget{Mid: m.Mid, DbId: m.DbId})
	}
	return out, nil
}
