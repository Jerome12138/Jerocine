package repository

import (
	"context"
	"time"

	"server/internal/domain/entity"
)

// 仓储端口 (port): service 依赖这些接口, 由 repository/mysql 实现 (依赖倒置)。
// 所有方法只接收 context (事务经 ctx 传播, 见 tx.go), 不泄漏 *gorm.DB。

// MovieRepository 影片详情主表。
type MovieRepository interface {
	GetByMid(ctx context.Context, mid int64) (*entity.Movie, error) // 未命中返回 domain.ErrMovieNotFound; 已软删视为未命中
	// GetByMidIncludingDeleted 同 GetByMid, 但不排除已软删的影片。后台查看/恢复需要能读到它们。
	GetByMidIncludingDeleted(ctx context.Context, mid int64) (*entity.Movie, error)
	Upsert(ctx context.Context, m *entity.Movie) error
	// SetDouban 写入豆瓣 id/评分（真相源 movie 与影子表 movie_search 同时写）。
	SetDouban(ctx context.Context, mid int64, dbId int64, dbScore float64) error
	// UpdateDbScore 只更新评分（movie + movie_search），用于定时同步。
	UpdateDbScore(ctx context.Context, mid int64, dbScore float64) error
	// CountDoubanMissing 有豆瓣 id 但没评分的影片数（补查进度展示用）。
	CountDoubanMissing(ctx context.Context) (int64, error)
	// CountDoubanMissingAfter 只统计 mid > afterMid 的欠账（补查"剩余"口径：随批次递减）。
	CountDoubanMissingAfter(ctx context.Context, afterMid int64) (int64, error)
	// ListDoubanSyncTargets 近半年同步的片单（按上线日期，pub_date 倒序）。只取 mid/db_id。
	ListDoubanSyncTargets(ctx context.Context, monthFrom string, limit int) ([]DoubanTarget, error)
	// ListDoubanBackfillTargets 欠账补查的片单（有 id 无分，按 mid 游标升序）。
	ListDoubanBackfillTargets(ctx context.Context, afterMid int64, limit int) ([]DoubanTarget, error)
	BatchUpsert(ctx context.Context, list []entity.Movie) error
	Delete(ctx context.Context, mid int64) error
	// SoftDelete 打软删标记(deletedAt 毫秒时间戳, 供后台展示删除时间)。
	SoftDelete(ctx context.Context, mid, deletedAt int64) error
	// Restore 清除软删标记。
	Restore(ctx context.Context, mid int64) error
	// ListYearSuspicious 取年份越界的影片（脏年候选），供 year-verify worker 逐条核实。
	ListYearSuspicious(ctx context.Context, limit int) ([]entity.Movie, error)
	// SetYear 直接改写影片年份（核实成功回填 / 核实失败置 0）。
	SetYear(ctx context.Context, mid int64, year int) error
	// ListMissingBackdropsByMids 取指定 mid 中尚未回填横图的影片(TMDB worker 用, 范围仅首页轮播集合)。
	// 排除未软删外的行(软删/空片名)与 backdrop 非空(含 '-' 哨兵)的行。
	ListMissingBackdropsByMids(ctx context.Context, mids []int64) ([]entity.Movie, error)
	// UpdateBackdrop 回填横图(url 可为 tmdb.MissMark 哨兵)。返回是否有行被更新。
	UpdateBackdrop(ctx context.Context, mid int64, url string) (bool, error)
	// UpdateTmdb 记录影片的 TMDB 身份(横图回填命中时写入; kind = movie/tv)。
	UpdateTmdb(ctx context.Context, mid, tmdbID int64, kind string) error
	// MidsByActor 按演员名精确归集影片 mid(演员影片列表页, 详情页演员名可点进入)。
	// actor 列按分隔符(半/全角逗号、顿号、斜杠、分号、空白)切分后等值成员匹配,
	// 避免 "张翰" 误中 "张翰文"。排序与公开列表一致(hot_score → hits → mid),
	// 已软删行与隐藏分类(film_visible=false)排除。返回全量命中, 分页由调用方切片。
	MidsByActor(ctx context.Context, name string) ([]int64, error)
	// DbIdsByMids 批量取豆瓣 subject id(>0 的行) —— 源数统计与详情装配同键集所需
	// (movie_search 读模型无 db_id 列)。
	DbIdsByMids(ctx context.Context, mids []int64) (map[int64]int64, error)
	Truncate(ctx context.Context) error

	// ---- 榜单热度(豆瓣榜单刷新任务用, 见 service/hot_service.go) ----
	// 注意: db_id 只存在于 movie 表 —— 按 db_id 匹配必须查主表, 读模型 movie_search 无该列。

	// HotCandidatesByDbIds 按豆瓣 subject id 批量取本地候选行(首选匹配: 精确)。
	// 同一 db_id 可能对应多行(库里 16,755 组重复, 多为"正片 + 电影解说"配对), 由调用方择优。
	HotCandidatesByDbIds(ctx context.Context, dbIds []int64) ([]HotCandidate, error)
	// HotCandidatesByKeyword 用 FULLTEXT 取与该片名相关的本地候选行(兜底匹配)。
	// 只是**候选**: 调用方还要做归一化片名 + 年份 + 编导的三重校验, 唯一命中才采用。
	HotCandidatesByKeyword(ctx context.Context, keyword string, limit int) ([]HotCandidate, error)
	// ListHotBoard 当前在榜行(hot_rank > 0), 刷新任务据此把掉榜片回落到兜底分。
	ListHotBoard(ctx context.Context) ([]HotCandidate, error)
	// ApplyHot 写入榜单热度(db_id/db_score 仅在入参非 0 时回填), 事务内双写 movie 与 movie_search。
	// 返回 movie 表实际更新的行数。
	ApplyHot(ctx context.Context, rows []HotRow) (int, error)
	// ReplaceHotBoardItems 全量替换热榜快照表 hot_board_item(事务内 DELETE ALL + 批量 INSERT)。
	// 仅在一轮榜单刷新可信且 ApplyHot 成功后调用, 失败保留旧快照(由调用方决定是否调用)。
	ReplaceHotBoardItems(ctx context.Context, items []HotBoardItem, refreshAt int64) error
	// ReplaceHotBoardCandidates 全量替换轮播候选表 hot_board_candidate(事务内 DELETE ALL + 批量 INSERT)。
	ReplaceHotBoardCandidates(ctx context.Context, cands []HotBoardCandidate, refreshAt int64) error
}

// SearchRepository 物化卡片/检索宽表 (读模型) + 影子表重建。
// 接口隔离便于未来把检索换成 meilisearch 等外部引擎。
// DomainRule 源站域名替换公告规则（macrep 工具）
type DomainRule struct {
	ID          int64
	Field       string
	FieldLabel  string // 目标列中文名：视频封面 / 视频播放 / 视频下载
	RuleType    string // 公告分类：视频封面替换 / 视频播放地址 / 视频下载地址
	Scope       string // 生效范围：master 主站 / slave 从站
	SourceCode  string // scope=slave 时的采集源 id，空=全部从站
	FromHost    string
	ToHost      string
	SourceKey   string // 来源站标识：lz / manual …
	SourceURL   string // 来源页完整 URL（卡片上可点开原文）
	AnnouncedAt int64
	State       string
	Note        string // 本工具的**操作备注**（如"已替换 1234 行"），不存源站文案
	SourceNote  string // 源站备注（已去掉 ops 标记）
	CreatedAt   int64
	UpdatedAt   int64
}

// PicPreview 封面替换预览的一行
type PicPreview struct {
	Mid    int64
	Before string
	After  string
}

type SearchRepository interface {
	GetByMid(ctx context.Context, mid int64) (*entity.MovieSearch, error)
	GetByMids(ctx context.Context, mids []int64) ([]entity.MovieSearch, error)
	// TopByPidSorted 取某一级分类下某排序维度的前 N 条 (首页区块 / 分类三榜用, 不分页不 count → 根治首页无谓 COUNT)。
	TopByPidSorted(ctx context.Context, pid int64, sort ClassifySort, limit int) ([]entity.MovieSearch, error)
	// ---- 域名替换（macrep）----
	// InsertDomainRuleWithMerge 同一事务内：不存在则插入；新增成功时把同
	// (field, from_host, scope, source_code) 的更早 pending 行标 merged。
	// 返回 (created, id, mergedRows)。mergedRows=0 表示没有旧行被归档。
	InsertDomainRuleWithMerge(ctx context.Context, r DomainRule) (bool, int64, int64, error)
	// DomainRuleStats 全量计数：各状态计数 + total + stale(公告早于 staleBefore 的 pending)。
	DomainRuleStats(ctx context.Context, staleBefore int64) (counts map[string]int64, total, stale int64, err error)
	// AnnotateSiblingRules 执行替换后给同域名的其它 pending 规则加提示（不改状态）。
	AnnotateSiblingRules(ctx context.Context, field, fromHost, appliedTo string, keepID int64) (int64, error)
	// UpdateDomainRule 人工编辑单条规则（原地改）。
	UpdateDomainRule(ctx context.Context, id int64, r DomainRule) error
	ListDomainRules(ctx context.Context, state, keyword string, page, size int) ([]DomainRule, int64, error)
	GetDomainRule(ctx context.Context, id int64) (*DomainRule, error)
	SetDomainRuleState(ctx context.Context, id int64, state, note string) error
	CountCoverHost(ctx context.Context, host string) (int64, error)
	PreviewCoverReplace(ctx context.Context, fromHost, toHost string, limit int) ([]PicPreview, error)
	// GetImgFallbackHosts / SetImgFallbackHosts 读写 site_config.img_fallback_hosts
	//（前端 BaseImage 的图床兜底列表：第一项主图床，其余备用，路径原样保留）。
	// ApplyCoverReplace 分批把 cover 里的 "://from/" 换成 "://to/"：
	// **主键游标**分批（避免 LIKE 全表扫退化成 O(n²)）、每批先写审计再更新、支持批间 sleep 与 ctx 中断。
	// 幂等：已替换过的行不再命中 LIKE，重复执行 0 行。onProgress 可空。
	ApplyCoverReplace(ctx context.Context, ruleID int64, fromHost, toHost string, batch, sleepMs int, onProgress func(done, updated int64)) (int64, error)
	// PlaySiteIDs 解析播放规则作用到哪些采集源（master=主站，否则从站；code 非空则限定该源）。
	PlaySiteIDs(ctx context.Context, master bool, code string) ([]string, error)
	// CountPlayHost 统计这些源里含旧域名的播放源行数。
	CountPlayHost(ctx context.Context, sites []string, host string) (int64, error)
	// PreviewPlayReplace 播放地址替换预览（每行取第一条命中链接的 before/after）。
	PreviewPlayReplace(ctx context.Context, sites []string, fromHost, toHost string, limit int) ([]PicPreview, error)
	// ApplyPlayReplace 分批替换 episodes_json 里的播放域名（重算 content_hash）。
	ApplyPlayReplace(ctx context.Context, ruleID int64, sites []string, fromHost, toHost string, batch, sleepMs int, onProgress func(done, updated int64)) (int64, error)
	GetImgFallbackHosts(ctx context.Context) (string, error)
	SetImgFallbackHosts(ctx context.Context, v string) error
	// TopHotAll 全站跨类别热榜(首页「热门榜单」行, 不按 pid) —— 与分类页排行榜共用同一排序键。
	TopHotAll(ctx context.Context, limit int) ([]entity.MovieSearch, error)
	// TopScoreByPid 某一级分类的高分榜(口径见 docs/榜单热度方案 §3.5: db_score > 0 且排除"解说")。
	TopScoreByPid(ctx context.Context, pid int64, limit int) ([]entity.MovieSearch, error)
	// CountScoredByPid 该一级分类有评分的影片数 —— 为 0 时分类页不返回高分榜分区(前端隐藏入口)。
	CountScoredByPid(ctx context.Context, pid int64) (int64, error)
	// HotBoardPage 热榜页: board 空=全榜视图(hot_rank>0, 无 JOIN, 按热度动态排序);
	// board 指定=单榜视图(JOIN hot_board_item, 默认按该榜位次排序)。两种视图都动态对枪版做降级。
	HotBoardPage(ctx context.Context, board string, spec FilterSpec, sort string, page Page) ([]HotBoardMember, int64, error)
	// HotBoardMembers 热榜快照成员 JOIN 影片读模型(每日候选派生用; 剔除软删/隐藏分类)。
	HotBoardMembers(ctx context.Context) ([]HotBoardMember, error)
	// HotBoardCandidates 读取每日算好的轮播候选(按 weight_pos 升序); 影片可见性由调用方二次校验。
	HotBoardCandidates(ctx context.Context) ([]HotBoardCandidate, error)
	// HotBoardFilterFacets 热榜筛选维度(年份/地区/语言, 聚合范围为当前在榜影片)。
	HotBoardFilterFacets(ctx context.Context) (*HotBoardFilterFacets, error)
	// Filter 多维筛选分页 (含 pid+sort 的可翻页浏览; 返回数据与总数)。
	Filter(ctx context.Context, spec FilterSpec, page Page) ([]entity.MovieSearch, int64, error)
	// SearchKeyword 关键字检索 (FULLTEXT ngram)。deleted 取 DeletedExclude/DeletedOnly/DeletedInclude。
	// includeHidden=false(公开口径)剔除隐藏分类影片, true(管理口径)不过滤 —— 见 FilterSpec.IncludeHidden。
	// sort 为排序键(hot/latest/update_stamp/score 及旧别名, 白名单见 search_repo.orderForSpec);
	// 空/未识别时回退 update_stamp DESC(与历史行为一致 —— 公开搜索固定最近更新)。
	SearchKeyword(ctx context.Context, keyword string, deleted int, includeHidden bool, sort string, page Page) ([]entity.MovieSearch, int64, error)
	// CountCreatedSince 统计 created_at(毫秒) >= sinceMillis 的影片数 (仪表盘今日/近一周新增)。
	CountCreatedSince(ctx context.Context, sinceMillis int64) (int64, error)
	// CountCreatedByDay 按自然日分桶统计 created_at(毫秒) >= sinceMillis 的影片数（不计已删；仪表盘 sparkline）。
	CountCreatedByDay(ctx context.Context, sinceMillis int64) ([]DayCount, error)
	// CountFilmsByCategory 各分类在架影片数(后台分类管理展示): 返回 pid 维度与 cid 维度两张计数表。
	CountFilmsByCategory(ctx context.Context) (pids, cids map[int64]int64, err error)
	// Related 相关推荐候选 (按 cid + 名称/标签, 内存抽样在 service 层)。
	Related(ctx context.Context, seed RelatedSeed, candidateLimit int) ([]entity.MovieSearch, error)
	// TagOptions 7 维筛选标签 (查询期 GROUP BY 聚合, 不再靠采集期 ZIncrBy)。
	TagOptions(ctx context.Context, pid int64) (*FilterOptions, error)

	Upsert(ctx context.Context, m *entity.MovieSearch) error
	BatchUpsert(ctx context.Context, list []entity.MovieSearch) error
	Delete(ctx context.Context, mid int64) error
	// SoftDelete 给读模型打软删标记, 与 movie 同步。
	SoftDelete(ctx context.Context, mid, deletedAt int64) error
	// Restore 清除读模型的软删标记。
	Restore(ctx context.Context, mid int64) error
	// SyncDeletedFromMovie 把 movie.deleted_at 回灌到 movie_search。
	// 由 ShadowCommit 在**换表前**对影子表调用(换表会重建读模型、丢失删除态), 也可单独触发做修复。幂等。
	SyncDeletedFromMovie(ctx context.Context) error
	// UpdateBackdrop 回填横图读模型列(与 movie.backdrop 由 TMDB worker 双写同步)。
	UpdateBackdrop(ctx context.Context, mid int64, url string) error

	// 全量重采无空窗影子表生命周期: Begin(建 movie_search_next) → Write(批量灌) → Commit(回灌删除态 + RENAME 原子切换 + drop old)。
	ShadowBegin(ctx context.Context) error
	ShadowWrite(ctx context.Context, list []entity.MovieSearch) error
	ShadowCommit(ctx context.Context) error
	Truncate(ctx context.Context) error
}

// DoubanTarget 一条待刷评分的片
type DoubanTarget struct {
	Mid  int64
	DbId int64
	Name string
	Year int
}

// PlaySourceRepository 多源播放。
type PlaySourceRepository interface {
	UpsertBatch(ctx context.Context, list []entity.MoviePlaySource) error
	ListByMid(ctx context.Context, mid int64) ([]entity.MoviePlaySource, error)
	GetByMatchKeys(ctx context.Context, siteId string, matchKeys []string) ([]entity.MoviePlaySource, error)
	Truncate(ctx context.Context) error
	// PlayIDsBySite 取该源全部源行 id（走 site 索引），并返回其中最大 id。
	// 最大 id 用作**删除上界**：删除期间新采进来的行 id 更大，天然不被误删（防竞态）。
	PlayIDsBySite(ctx context.Context, siteId string) (ids []int64, maxID int64, err error)
	// DeleteEpidByRowIDs 按源行 id 分批删派生表（走 uk_row_ep 索引）；返回删除行数。
	// 注意：movie_episode_epid **没有 site_id 前缀索引**，按 site_id 删会全表扫，必须走本方法。
	DeleteEpidByRowIDs(ctx context.Context, rowIDs []int64) (int64, error)
	// DeletePlayBySiteUpTo 删该源 <= maxID 的源行（同步，走 site 索引）。
	DeletePlayBySiteUpTo(ctx context.Context, siteId string, maxID int64) (int64, error)
	// GetByID 按主键取一条源行（后台「重复源行」删除前校验归属用）。
	GetByID(ctx context.Context, id int64) (*entity.MoviePlaySource, error)
	// DeleteByID 按主键删一条源行；调用方负责先删派生表与清缓存。返回删除行数。
	DeleteByID(ctx context.Context, id int64) (int64, error)
	// CountBySite 各采集源已采集播放源行数(已采集片数), 一次 GROUP BY site_id。
	CountBySite(ctx context.Context) (map[string]int64, error)
	// ListSlimByMidsOrKeys 一批影片的源行瘦身投影: 主源行(mid 命中) + 补充源行(match_key 命中),
	// 供管理列表"源数"列按详情页口径统计。mid 与 match_key 各走一次索引扫描(OR 的 index_merge
	// 在大表上不稳), 两段由调用方合并; 只投影四列, 不触碰巨大的 episodes_json。
	ListSlimByMidsOrKeys(ctx context.Context, mids []int64, matchKeys []string) ([]SlimSourceRow, error)
}

// SlimSourceRow 源行瘦身投影(统计用)。
// Mid 可空: 补充源行(跨站按 match_key 关联)不写 mid —— 线上 74% 源行 mid=NULL(2026-11-07 实测)。
// YearFacet 年份筛选项（含数量）
type YearFacet struct {
	Year  int `json:"year"`
	Count int `json:"count"`
}

// CatFacet 分类筛选项（含数量）—— Name 由前端用分类表映射，后端不查维表
type CatFacet struct {
	Pid   int64 `json:"pid"`
	Count int   `json:"count"`
}

type SlimSourceRow struct {
	Mid      *int64
	MatchKey string
	SiteId   string
	PlayFrom string
}

// CategoryRepository 分类。
type CategoryRepository interface {
	All(ctx context.Context) ([]entity.Category, error)
	Get(ctx context.Context, id int64) (*entity.Category, error)
	Upsert(ctx context.Context, c *entity.Category) error
	BatchUpsert(ctx context.Context, list []entity.Category) error
	Delete(ctx context.Context, id int64) error
	// DeleteByPid 删除某节点的全部直接子分类(树只有两级, 级联删除用)。
	DeleteByPid(ctx context.Context, pid int64) error
}

// CollectSourceRepository 采集源。
type CollectSourceRepository interface {
	List(ctx context.Context, onlyEnabled bool) ([]entity.CollectSource, error)
	Get(ctx context.Context, id string) (*entity.CollectSource, error)
	ExistsByUri(ctx context.Context, uri string, excludeId string) (bool, error)
	Upsert(ctx context.Context, s *entity.CollectSource) error
	Delete(ctx context.Context, id string) error
}

// SourceHealthRepository 采集源健康度 (一源一行快照)。
type SourceHealthRepository interface {
	Get(ctx context.Context, sourceId string) (*entity.SourceHealth, error) // 未命中返回 domain.ErrNotFound
	List(ctx context.Context) ([]entity.SourceHealth, error)
	Upsert(ctx context.Context, h *entity.SourceHealth) error
}

// SourceSpeedSampleRepository 采集源测速样本 (每次测速一条, P90 与 30 天滚动保留用)。
type SourceSpeedSampleRepository interface {
	Insert(ctx context.Context, samples []entity.SourceSpeedSample) error
	// P90Since 近窗口(sinceMs 起)每源「播放侧成功样本」的 P90 延时与样本数
	// (播放侧 = kind app/play; SQL 窗口函数算, 不全量拉明细)。
	P90Since(ctx context.Context, sinceMs int64) ([]entity.SourceSpeedP90, error)
	// DominantResolutionSince 近窗口每源「出现最多的非空分辨率」(样本里的主分辨率; 无样本的源不出现)。
	DominantResolutionSince(ctx context.Context, sinceMs int64) ([]entity.SourceSpeedResolution, error)
	DeleteBefore(ctx context.Context, beforeMs int64) (int64, error)
}

// CronTaskRepository 定时任务。
type CronTaskRepository interface {
	List(ctx context.Context) ([]entity.CronTask, error)
	Get(ctx context.Context, id int64) (*entity.CronTask, error)
	Upsert(ctx context.Context, t *entity.CronTask) error
	Delete(ctx context.Context, id int64) error
}

// CollectFailureRepository 采集页级失败台账。
// 记录页级失败 → 让"补采"成为可能(此前失败页只会丢, 事后连丢的是哪页都查不到)。
type CollectFailureRepository interface {
	// Record 落一条失败记录; 同源+同页+同参数(小时)若仍在待处理, 则累加 attempts 并刷新原因/时间, 不另起一行。
	Record(ctx context.Context, f *entity.CollectFailure) error
	// ListPending 取待补采记录, 按失败时间升序; ids 非空时只取这些 id。
	ListPending(ctx context.Context, ids []int64, limit int) ([]entity.CollectFailure, error)
	// List 后台列表(status 为 entity.FailureStatusAny 时不过滤), 按时间倒序分页。
	List(ctx context.Context, status int8, page Page) ([]entity.CollectFailure, int64, error)
	// MarkHandled 按 id 置为已处理。
	MarkHandled(ctx context.Context, ids []int64) error
	// MarkHandledIncrementalCovered 把同源、同为增量(hours 在 (0, windowHours])、失败时间不早于
	// sinceMs(宽窗起点)的待处理记录一并置为已处理 —— 一次扩窗重扫已覆盖这些页, 不必再逐条重放。
	MarkHandledIncrementalCovered(ctx context.Context, sourceId string, sinceMs int64, windowHours int) (int64, error)
	// DeleteHandled 清空已处理记录, 返回删除条数。
	DeleteHandled(ctx context.Context) (int64, error)
	// CountPending 待补采条数。
	CountPending(ctx context.Context) (int64, error)
}

// SiteConfigRepository 站点配置 (单行)。
type SiteConfigRepository interface {
	Get(ctx context.Context) (*entity.SiteConfig, error)
	Save(ctx context.Context, c *entity.SiteConfig) error
}

// BannerRepository 首页轮播配置。
type BannerRepository interface {
	// ListEnabled 当前生效的 Banner(启用且在生效窗口内), 按 sort/id 升序。
	// now 由调用方传入, 便于测试固定时间。
	ListEnabled(ctx context.Context, now int64) ([]entity.Banner, error)
	// ListAll 后台全量列表, 按 sort/id 升序。
	ListAll(ctx context.Context) ([]entity.Banner, error)
	// Get 按 id 取单条; 不存在返回 domain.ErrNotFound。
	Get(ctx context.Context, id int64) (*entity.Banner, error)
	Create(ctx context.Context, b *entity.Banner) error
	// Update 按 id 整体覆盖可编辑字段。
	Update(ctx context.Context, b *entity.Banner) error
	// UpdateSort 只更新排序值(排序重排专用, 不碰其余字段)。
	UpdateSort(ctx context.Context, id int64, sort int) error
	Delete(ctx context.Context, id int64) error
}

// LiveSourceRepository 直播源（m3u 播放列表）配置。
type LiveSourceRepository interface {
	// ListEnabled 启用的直播源, 按 sort/id 升序（公开端点）。
	// 健康度阶梯停用（迁移 000078）：失败按 30min -> 24h -> 长期 递增，成功清零，管理端可恢复
	RecordLiveSourceFail(ctx context.Context, id int64) (int64, error)
	RecordLiveSourceSuccess(ctx context.Context, id int64) error
	ResetLiveSourceHealth(ctx context.Context, id int64) error
	// ListNeedProbe 待复探的源（启用中 + 曾失败过 + 未长期停用），按最近失败时间升序
	ListNeedProbe(ctx context.Context, limit int) ([]entity.LiveSource, error)
	ListEnabled(ctx context.Context) ([]entity.LiveSource, error)
	// ListAll 后台全量列表, 按 sort/id 升序。
	ListAll(ctx context.Context) ([]entity.LiveSource, error)
	// Get 按 id 取单条; 不存在返回 domain.ErrNotFound。
	Get(ctx context.Context, id int64) (*entity.LiveSource, error)
	Create(ctx context.Context, s *entity.LiveSource) error
	// Update 按 id 整体覆盖可编辑字段。
	Update(ctx context.Context, s *entity.LiveSource) error
	// UpdateSort 只更新排序值（重排专用，不碰其余字段，避免整体覆盖丢 kind/epg_url）。
	UpdateSort(ctx context.Context, id int64, sort int) error
	Delete(ctx context.Context, id int64) error
}

// LiveChannelStateRepository 直播频道状态（覆盖层）。
type LiveChannelStateRepository interface {
	// ListBySource 该源全部覆盖条目(含隐藏/自定义), 按 id 升序。
	ListBySource(ctx context.Context, sourceID int64) ([]entity.LiveChannelState, error)
	// Upsert 按 (source_id, url) 覆盖写入(hidden/display_name/name/group_name/is_custom)。
	Upsert(ctx context.Context, st *entity.LiveChannelState) error
	// Delete 物理删除(自定义频道的删除); 不存在返回 domain.ErrNotFound。
	Delete(ctx context.Context, sourceID int64, url string) error
	// DeleteBySource 删该源全部覆盖条目(源删除时级联)。
	DeleteBySource(ctx context.Context, sourceID int64) error
}

// AppVersionRepository APK 版本。
type AppVersionRepository interface {
	// Latest 该渠道 version_code 最大的一条（**不论生效/失效** —— 给「新构建号必须更大」的校验用）。
	Latest(ctx context.Context, channel int8) (*entity.AppVersion, error)
	List(ctx context.Context, page Page) ([]entity.AppVersion, int64, error)
	Create(ctx context.Context, v *entity.AppVersion) error
	// Get 按 id 取一条（可能不存在 → domain.ErrNotFound）。
	Get(ctx context.Context, id int64) (*entity.AppVersion, error)
	// ListActive 该渠道**生效中**（active=1）的全部记录，version_code 降序。
	ListActive(ctx context.Context, channel int8) ([]entity.AppVersion, error)
	// SetActive 只改生效状态（手工 生效/失效，以及同组旧版本自动失效都走这里）。
	SetActive(ctx context.Context, id int64, active bool) error
	// UpdateChangelog 只改更新说明（2026-12-28：「允许编辑版本的说明」）。
	UpdateChangelog(ctx context.Context, id int64, changelog string) error
}

// FileRepository 图库元数据 (二进制走 BlobStore)。
type FileRepository interface {
	// GetCoversByRelevance 批量取影片封面 (type=0), 命中 idx_relevance, 根治全表扫。
	GetCoversByRelevance(ctx context.Context, relevanceIds []int64) (map[int64]string, error)
	Create(ctx context.Context, f *entity.FileInfo) error
	Delete(ctx context.Context, id int64) error
	List(ctx context.Context, page Page) ([]entity.FileInfo, int64, error)
}

// UserRepository 用户。
type UserRepository interface {
	GetByName(ctx context.Context, name string) (*entity.User, error) // 未命中返回 domain.ErrUserNotFound
	// GetByEmail 按注册邮箱查(唯一索引 uk_users_email); 未命中返回 domain.ErrUserNotFound。
	// 注册查重 / 登录时申请态反馈(P2)用。
	GetByEmail(ctx context.Context, email string) (*entity.User, error)
	GetById(ctx context.Context, id uint) (*entity.User, error)
	Create(ctx context.Context, u *entity.User) error
	List(ctx context.Context, page Page) ([]entity.User, int64, error)
	UpdatePassword(ctx context.Context, id uint, hashed string) error
	// 管理后台用户管理
	ListPaged(ctx context.Context, keyword string, page Page) ([]entity.User, int64, error)
	SetDisabled(ctx context.Context, id uint, disabled bool) error
	UpdateProfile(ctx context.Context, id uint, p UserProfile) error
	// Delete 硬删用户, 并连同清理其观看历史/收藏/跳过设置(无外键, 避免孤儿数据)。
	Delete(ctx context.Context, id uint) error
}

// UserProfile 后台编辑用户的可改字段(密码走 UpdatePassword)。
// Email 空串 = 解绑邮箱(落 NULL: users.email 唯一索引下多 NULL 合法, ” 只允许一个)。
type UserProfile struct {
	Name  string
	Role  int
	Email string
	// ResetVerified 邮箱发生变化时置真: 管理员直接填的地址没走验证链路, 应重新标记未验证。
	ResetVerified bool
}

// TaskRunFilter 任务台账筛选(空字段忽略)。
type TaskRunFilter struct {
	Status string
	Type   string
	// CronId >0 时只取该定时任务的行（历史页"从计划任务跳过来"按单个采集任务过滤）
	CronId int64
	// Ignored nil=不过滤 / true=只看已忽略 / false=只看未忽略（异常页默认 false）
	Ignored *bool
}

// RegisterApplyRepository 申请注册审核行 (table: register_apply, P2)。
// 申请时不收密码; 审批通过发一次性激活链接, 用户到站设密码才落 users。
type RegisterApplyRepository interface {
	// Create 落一条 pending 申请。
	Create(ctx context.Context, a *entity.RegisterApply) error
	// GetById 按 id 取; 未命中返回 domain.ErrNotFound。
	GetById(ctx context.Context, id int64) (*entity.RegisterApply, error)
	// GetByEmail 取某邮箱的最新一条申请(重申会新开行); 未命中返回 domain.ErrNotFound。
	GetByEmail(ctx context.Context, email string) (*entity.RegisterApply, error)
	// LatestByAccount 按用户名或邮箱取最新一条(登录申请态反馈用); 未命中返回 domain.ErrNotFound。
	LatestByAccount(ctx context.Context, account string) (*entity.RegisterApply, error)
	// List 后台列表: status 为 entity.ApplyStatusAny 时不过滤; keyword 非空按用户名/邮箱模糊过滤;
	// 按时间倒序分页。
	List(ctx context.Context, keyword string, status int8, page Page) ([]entity.RegisterApply, int64, error)
	// Approve pending → approved(清空驳回理由), 写 reviewed_by/at。影响行数为 0 时返回 ErrConflict。
	Approve(ctx context.Context, id int64, reviewedBy int64) error
	// Reject pending → rejected + 必填理由, 写 reviewed_by/at。影响行数为 0 时返回 ErrConflict。
	Reject(ctx context.Context, id int64, reviewedBy int64, reason string) error
	// MarkActivated 激活完成(密码设好)时间戳。
	MarkActivated(ctx context.Context, id int64, at time.Time) error
}

// TaskRunRepository 任务运行台账。
type TaskRunRepository interface {
	Create(ctx context.Context, r *entity.TaskRun) error
	// Update 更新可变动字段(状态/进度/结果/错误/结束时间)。
	Update(ctx context.Context, r *entity.TaskRun) error
	Get(ctx context.Context, id int64) (*entity.TaskRun, error)
	// List 按时间倒序分页。
	List(ctx context.Context, f TaskRunFilter, page Page) ([]entity.TaskRun, int64, error)
	// LatestByCron 每个定时任务最近一次运行(cron_id ∈ ids), 返回 map[cronId]TaskRun。
	LatestByCron(ctx context.Context, cronIds []int64) (map[int64]entity.TaskRun, error)
	// CountPendingFailedSince 统计某时间点后"仍待处理"的失败数（其后没有同任务成功）。
	// 用于概览卡："今日失败 N（自愈 M）"，M = 失败数 - 待处理数。
	CountPendingFailedSince(ctx context.Context, sinceMs int64) (int64, error)
	// CountSince 统计某时间点后的成功/失败任务数(统计卡用)。
	CountSince(ctx context.Context, sinceMs int64) (success, failed int64, err error)
	// CountRunning 运行中(running)任务数(统计卡用)。
	// excludeSourceIds 非空时剔除这些源的行 —— 同一次采集同时有 Redis 活跃 job 与
	// 台账 running 行, 统计卡把两口径直加前先按源去重, 避免一个任务数成两个。
	CountRunning(ctx context.Context, excludeSourceIds []string) (int64, error)
	// CountRunningByType 统计某任务类型（可选按 cronId）当前在跑的条数 —— 重跑幂等判据。
	CountRunningByType(ctx context.Context, taskType string, cronId int64) (int64, error)
	// ListUnhandledFailed 列出**未处理**的失败：failed 且未忽略，且其后没有同一任务的成功运行。
	//
	// 为什么需要"未处理"这个口径（2026-11-26 用户要求）：台账是纯追加的，"失败行"永不消失，
	// 于是重跑成功后旧失败仍挂在异常列表里 —— 线上实测 289 条历史失败**全部**已被后续成功覆盖，
	// 却被当成"待处理异常"展示。按"其后是否有成功"判未处理，异常列表才只剩真正需要人看的。
	ListUnhandledFailed(ctx context.Context, limit int) ([]entity.TaskRun, error)
	// SetIgnored 标记/取消"已忽略"（异常处理用；不删行）。
	SetIgnored(ctx context.Context, id int64, ignored bool) error
	// PruneBefore 删除早于 beforeMs 的**终态**记录（分批；不删 running），供历史保留 30 天用。
	PruneBefore(ctx context.Context, beforeMs int64, limit int) (int64, error)
	// MarkInterrupted 把全部 running 行标记为 failed(服务重启导致的中断), 避免幽灵"运行中"行。
	MarkInterrupted(ctx context.Context) error
}

// TaskSettingRepository 内置任务配置（统一任务中心）；表里只存"用户改过的值"。
type TaskSettingRepository interface {
	List(ctx context.Context) (map[string]entity.TaskSetting, error)
	Get(ctx context.Context, key string) (entity.TaskSetting, bool, error)
	Upsert(ctx context.Context, s entity.TaskSetting) error
	// SetEnabled 单独改启用位（false 也要落库，与 Upsert 的"非空才覆盖"不同）
	SetEnabled(ctx context.Context, key string, enabled bool, now int64) error
}

// HistoryRepository 观看历史。
type HistoryRepository interface {
	Upsert(ctx context.Context, h *entity.UserHistory) error
	List(ctx context.Context, userId int64, page Page) ([]entity.UserHistory, int64, error)
	Delete(ctx context.Context, userId, mid int64) error
	Clear(ctx context.Context, userId int64) error
}

// FavoriteRepository 收藏。
type FavoriteRepository interface {
	Add(ctx context.Context, f *entity.UserFavorite) error // 幂等
	Remove(ctx context.Context, userId, mid int64) error
	List(ctx context.Context, userId int64, page Page) ([]entity.UserFavorite, int64, error)
	Exists(ctx context.Context, userId, mid int64) (bool, error)
	// TopFavorited 收藏最多的影片 (按 mid 计数 Top N)。
	TopFavorited(ctx context.Context, limit int) ([]MidCount, error)
}

// SkipSettingRepository 每用户每片片头/片尾跳过设置。
type SkipSettingRepository interface {
	List(ctx context.Context, userId int64) ([]entity.UserSkipSetting, error)
	Upsert(ctx context.Context, s *entity.UserSkipSetting) error // (user_id,mid) 冲突则更新
	Delete(ctx context.Context, userId, mid int64) error
}

// WebSettingRepository 每用户 Web 端设置快照 (JSON blob 整存整取, 见 entity.WebSetting)。
type WebSettingRepository interface {
	Get(ctx context.Context, userId int64) (*entity.WebSetting, error) // 未存过返回 (nil, nil)
	Upsert(ctx context.Context, s *entity.WebSetting) error            // (user_id) 冲突则更新
}

// TelemetryRepository 埋点入库 + 分析查询 + 问题闭环。
type TelemetryRepository interface {
	BatchInsert(ctx context.Context, list []entity.TelemetryEvent) error
	// DeleteNoise 清理历史脏数据: ua 为空/含任一 bot 子串, 或 path 属 junkPaths 的行。返回删除条数。
	DeleteNoise(ctx context.Context, botUASubstrings, junkPaths []string) (int64, error)
	// DeleteApiErrors 清理误记的 API HTTP 错误: extra.type='error' 且 category 以 'api-' 开头(如 api-4xx/api-5xx)。
	// 前端已停止把 HTTP 4xx/5xx 记成 error 事件, 此处一次性清历史。返回删除条数。
	DeleteApiErrors(ctx context.Context) (int64, error)
	// DeleteErrorsBefore 清理 beforeUnix 之前的错误事件(按龄保留): extra.type='error' 且 server_ts < 截止。返回删除条数。
	DeleteErrorsBefore(ctx context.Context, beforeUnix int64) (int64, error)
	// DeleteChunkNoise 清理 chunk 加载失败类噪声错误(部署自愈现象, 非真异常)。返回删除条数。
	DeleteChunkNoise(ctx context.Context) (int64, error)
	GetResolution(ctx context.Context, keyHash string) (*entity.TelemetryIssueResolution, error)
	UpsertResolution(ctx context.Context, r *entity.TelemetryIssueResolution) error

	// 分析查询 (sinceUnix=server_ts 秒下界, 0 不限)
	CountSince(ctx context.Context, sinceUnix int64) (int64, error)
	CountByCategory(ctx context.Context, sinceUnix int64) ([]CategoryCount, error)
	TopPaths(ctx context.Context, sinceUnix int64, limit int) ([]PathCount, error)
	// TopFilmViews pv 事件按 label(含 /filmDetail?link= 或 /play?id=) 分组计数, service 再解析 mid 聚合。
	TopFilmViews(ctx context.Context, sinceUnix int64, limit int) ([]PathCount, error)
	ApiPerf(ctx context.Context, sinceUnix int64, limit int) ([]ApiPerf, error)
	ListEvents(ctx context.Context, f TelemetryFilter, page Page) ([]entity.TelemetryEvent, int64, error)

	// 以下为前端看板契约(category=pv/api 计数, extra.type/extra.action 派生)
	OverviewStats(ctx context.Context, sinceUnix int64) (OverviewStats, error)
	ApiPerfByAction(ctx context.Context, sinceUnix int64, limit int) ([]ActionPerfAgg, error)
	ApiActionValues(ctx context.Context, sinceUnix int64, action string, limit int) ([]float64, error)
	// ListErrorIssues 按 issue(category,path,label) 聚合错误事件(见 TelemetryIssueAgg), latest_ts 倒序。
	// 不分页: 聚合后行数=窗口内 distinct issue 数, 状态过滤在 service 侧(需 resolution 时间分类),
	// total=过滤后计数, 分页由 service 内存完成 —— 旧实现先 SQL LIMIT 再内存过滤会把
	// 窗口外的 resolved/reopened 行永久挤出列表。
	ListErrorIssues(ctx context.Context, sinceUnix int64, frontendType string) ([]TelemetryIssueAgg, error)
	// DailyPV 按自然日分桶统计 pv 事件数（category='pv'），date 升序（仪表盘趋势条 / sparkline）。
	DailyPV(ctx context.Context, sinceUnix int64) ([]DayCount, error)
	// DailyErrors 按自然日分桶统计异常事件数（extra.type='error'）。
	DailyErrors(ctx context.Context, sinceUnix int64) ([]DayCount, error)
	GetResolutions(ctx context.Context, keyHashes []string) (map[string]*entity.TelemetryIssueResolution, error)
}
