package spider

import (
	"context"
	"fmt"
	"log"
	"math/rand"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/errclass"
	"server/internal/platform/blobstore"
)

// Engine 采集引擎: 拉取 → 解析 → 事务双写(movie+movie_search+play); 全量走影子表无空窗。
type Engine struct {
	fetcher  *Fetcher
	movie    repository.MovieRepository
	search   repository.SearchRepository
	play     repository.PlaySourceRepository
	category repository.CategoryRepository
	files    repository.FileRepository
	tx       repository.TxManager
	blob     blobstore.BlobStore
	failures repository.CollectFailureRepository // 页级失败台账(可空: 空则只打日志)
	maxG     int
	// limitsFn 并发上限的运行期提供者(后台「系统设置 → 采集性能」): nil 时用构造期默认。
	// 每轮采集读取一次, 改动下一轮生效, 不打断进行中的轮次。
	limitsFn func() Limits
}

// Limits 一轮采集的并发上限(总上限 + 主站/从站各自硬上限)。
type Limits struct {
	Max    int // 总并发上限
	Master int // 主站硬上限: 主站每页写 movie+search+play 三表, 过高会批量 InnoDB 死锁
	Slave  int // 从站硬上限: 从站只写播放源行, 但高并发会触发源站限流(实测 403)
}

// DefaultLimits 默认上限(2026-10-21 前是代码常量, 现已搬进后台, 这里只作兜底/构造期默认)。
func DefaultLimits() Limits { return Limits{Max: 32, Master: 12, Slave: 8} }

// clamp 把非法值(0/负)收敛成默认值, 防止后台写坏数据导致 0 并发或死锁上限消失。
func (l Limits) clamp() Limits {
	d := DefaultLimits()
	if l.Max <= 0 {
		l.Max = d.Max
	}
	if l.Master <= 0 {
		l.Master = d.Master
	}
	if l.Slave <= 0 {
		l.Slave = d.Slave
	}
	return l
}

// SetLimitsProvider 注入并发上限提供者(组合根接 site_config 读)。
func (e *Engine) SetLimitsProvider(fn func() Limits) { e.limitsFn = fn }

// limits 当前生效的并发上限: 优先提供者(每轮读一次), 未接线/异常时回落构造期默认。
func (e *Engine) limits() Limits {
	if e.limitsFn != nil {
		return e.limitsFn().clamp()
	}
	return Limits{Max: e.maxG, Master: DefaultLimits().Master, Slave: DefaultLimits().Slave}.clamp()
}

func NewEngine(
	m repository.MovieRepository, s repository.SearchRepository, p repository.PlaySourceRepository,
	c repository.CategoryRepository, f repository.FileRepository, tx repository.TxManager,
	blob blobstore.BlobStore, failures repository.CollectFailureRepository, maxGoroutine int,
) *Engine {
	if maxGoroutine <= 0 {
		maxGoroutine = 32
	}
	return &Engine{
		fetcher: NewFetcher(), movie: m, search: s, play: p, category: c,
		files: f, tx: tx, blob: blob, failures: failures, maxG: maxGoroutine,
	}
}

// Collect 对单个采集源执行一次采集。hours<=0 全量(主站走影子表), hours>0 增量。
// ctx 可被优雅停机取消: 取消后未开始的页不拉取, 收尾写(任务状态/缓存失效)经 finCtx 保证落地。
func (e *Engine) Collect(ctx context.Context, src *entity.CollectSource, hours int) (err error) {
	master := src.Grade == entity.GradeMaster
	cache.JobStart(finCtx(ctx), src.Id, src.Name, 0, hours)
	defer func() {
		if r := recover(); r != nil {
			log.Printf("spider Collect panic src=%s: %v", src.Id, r)
			cache.JobFail(finCtx(ctx), src.Id, "采集引擎 panic: "+fmt.Sprint(r))
		}
	}()

	// 主站: 分类缺失则先采分类
	if master {
		if cats, e2 := e.category.All(ctx); e2 == nil && len(cats) == 0 {
			if cl, e3 := e.fetcher.Categories(ctx, src); e3 == nil && len(cl) > 0 {
				if e4 := e.category.BatchUpsert(ctx, parseCategories(cl)); e4 == nil {
					cache.InvalidateCategory(finCtx(ctx))
				}
			}
		}
	}

	pageCount, err := e.fetcher.PageCount(ctx, src, hours)
	if err != nil || pageCount <= 0 {
		if pageCount <= 0 && err == nil {
			cache.JobSetState(finCtx(ctx), src.Id, cache.JobDone)
			return nil
		}
		cache.JobFail(finCtx(ctx), src.Id, "获取分页总数失败: "+err.Error())
		return err
	}
	cache.JobSetTotal(finCtx(ctx), src.Id, pageCount)

	full := hours <= 0
	if master && full {
		if err = e.search.ShadowBegin(ctx); err != nil {
			cache.JobFail(finCtx(ctx), src.Id, "影子表开启失败: "+err.Error())
			return err
		}
	}

	e.runPages(ctx, src, pageCount, hours, master, full)

	if master && full {
		if err = e.search.ShadowCommit(ctx); err != nil {
			cache.JobFail(finCtx(ctx), src.Id, "影子表提交失败: "+err.Error())
			return err
		}
	}
	if master {
		cache.InvalidateAfterCollect(finCtx(ctx))
	}
	// 收尾区分自然完成与中断: 此前只豁免 canceled, 且用可能已取消的 ctx 读状态
	// (停机时 Redis 读失败得 "" ≠ canceled 必然误判) —— 停机会把暂停中/进行中的任务
	// 洗成"已完成", 监控页进度 <100% 却显示完成, 管理员看不出任务被中断(每次发版必现)。
	// 现改用 finCtx 读状态: 用户取消保持 canceled; 暂停中被停机 / 停机且未采满 → 标记
	// error("服务重启中断"); 其余(自然跑完)置 done。
	st := cache.JobReadState(finCtx(ctx), src.Id)
	snap, _ := cache.JobSnapshot(finCtx(ctx), src.Id)
	switch {
	case st == cache.JobCanceled:
		// 用户取消: 保持 canceled, 不改写
	case st == cache.JobPaused || (ctx.Err() != nil && snap.Total > 0 && snap.Done < snap.Total):
		cache.JobFail(finCtx(ctx), src.Id, "服务重启中断，可重新触发采集")
	default:
		// 采集成功打一行完整日志: 此前成功路径完全无日志, 排障时"任务在跑却看不到活动"。
		log.Printf("spider: 采集完成 src=%s name=%s total=%d done=%d failed=%d",
			src.Id, snap.Name, snap.Total, snap.Done, snap.Failed)
		cache.JobSetState(finCtx(ctx), src.Id, cache.JobDone)
	}
	return nil
}

// waitIfPausedOrCanceled 暂停则轮询等待; 取消返回 false。
func (e *Engine) waitIfPausedOrCanceled(ctx context.Context, jobId string) bool {
	for {
		switch cache.JobReadState(ctx, jobId) {
		case cache.JobCanceled:
			return false
		case cache.JobPaused:
			select {
			case <-ctx.Done():
				return false
			case <-time.After(time.Second):
			}
		default:
			return true
		}
	}
}

// collectPage 拉取并落库一页。
func (e *Engine) collectPage(ctx context.Context, src *entity.CollectSource, pg, hours int, master, full bool) error {
	if !master {
		return e.collectSlavePage(ctx, src, pg, hours)
	}
	return e.collectMasterPage(ctx, src, pg, hours, full)
}

// concurrentPageMin 页数超过该值才允许并发(全量不限页数)。
// 增量窗口页数少(3h 仅 1~5 页), 单线程几十秒即可完成, 并发没有收益反而增加源站压力;
// 达到数百页的大窗口才值得并发提速。
const concurrentPageMin = 200

// deadlockRetries 页事务死锁重试次数(首次失败后最多再试 2 次)。
const deadlockRetries = 2

// effectiveWorkers 本轮实际并发数(纯函数, 便于单测):
//   - 源站要求限速(interval_ms >= 300) 或 增量且页数少 → 1(不并发, 免瞬时冲击)
//   - 否则 → min(总上限, 主站/从站硬上限, 页数)
func effectiveWorkers(lim Limits, pageCount int, master, full, throttled bool) int {
	if throttled || (!full && pageCount <= concurrentPageMin) {
		return 1
	}
	w := lim.Max
	if master && w > lim.Master {
		w = lim.Master
	}
	if !master && w > lim.Slave {
		w = lim.Slave
	}
	if w > pageCount {
		w = pageCount
	}
	if w < 1 {
		w = 1
	}
	return w
}

// runPages 分页采集, 并发策略:
//   - interval_ms >= 300 → 单线程限速(源站明确要求慢采, 每页间隔 interval_ms)
//   - 全量(hours<=0) 或 页数 > 200 → 并发: min(总上限, 主站/从站硬上限, 页数)
//     三者均由后台「系统设置 → 采集性能」维护(Limits), 每轮读取一次
//   - 其余(增量且页数少) → 单线程: 增量页少、完成快, 不并发以免对源站构成瞬时压力
func (e *Engine) runPages(ctx context.Context, src *entity.CollectSource, pageCount, hours int, master, full bool) {
	throttled := src.IntervalMs >= 300
	workers := effectiveWorkers(e.limits(), pageCount, master, full, throttled)

	pages := make(chan int, pageCount)
	for i := 1; i <= pageCount; i++ {
		pages <- i
	}
	close(pages)

	var wg sync.WaitGroup
	wg.Add(workers)
	for w := 0; w < workers; w++ {
		go func() {
			defer wg.Done()
			defer func() {
				if r := recover(); r != nil {
					log.Printf("spider worker panic src=%s: %v", src.Id, r)
					cache.JobIncrFailed(ctx, src.Id, 1)
				}
			}()
			for pg := range pages {
				if ctx.Err() != nil {
					return // 优雅停机: 剩余页不拉取也不记台账, 增量窗口滚动自会覆盖
				}
				if !e.waitIfPausedOrCanceled(ctx, src.Id) {
					return // 已取消
				}
				if err := e.collectPageWithRetry(ctx, src, pg, hours, master, full); err != nil {
					log.Printf("spider page src=%s pg=%d err=%v", src.Id, pg, err)
					cache.JobIncrFailed(ctx, src.Id, 1)
					e.recordFailure(ctx, src, pg, hours, err)
				} else {
					cache.JobIncrDone(ctx, src.Id, 1)
				}
				if throttled {
					time.Sleep(time.Duration(src.IntervalMs) * time.Millisecond)
				}
			}
		}()
	}
	wg.Wait()
}

// isDeadlock 判定 MySQL 死锁错误(Error 1213 / Deadlock found)。死锁是并发写事务的
// 偶发互锁(InnoDB 随机回滚受害者), 退避后重放同一页通常即成功, 不应直接记成永久失败页。
func isDeadlock(err error) bool {
	if err == nil {
		return false
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "1213") && strings.Contains(msg, "deadlock")
}

// collectPageWithRetry collectPage 的死锁重试包装: 命中 1213 时随机退避 50~150ms 重放,
// 仍失败才原样返回(由调用方记台账)。优雅停机 ctx 取消时立即中止, 不再重试。
// retryDelay 重试退避：死锁沿用 50~150ms 抖动；网络/5xx 用 0.5s→2s 指数退避，
// 且不低于该源自己的每页间隔（重试也必须服从执行层节流，否则等于放大压力）。
func retryDelay(code string, attempt int, src *entity.CollectSource) time.Duration {
	if code == errclass.CodeDeadlock {
		return time.Duration(50+rand.Intn(100)) * time.Millisecond
	}
	d := time.Duration(500*(1<<(attempt-1))) * time.Millisecond
	if d > 2*time.Second {
		d = 2 * time.Second
	}
	if src != nil && src.IntervalMs > 0 {
		if iv := time.Duration(src.IntervalMs) * time.Millisecond; iv > d {
			d = iv
		}
	}
	return d
}

func (e *Engine) collectPageWithRetry(ctx context.Context, src *entity.CollectSource, pg, hours int, master, full bool) error {
	var err error
	for attempt := 0; ; attempt++ {
		err = e.collectPage(ctx, src, pg, hours, master, full)
		if err == nil {
			return nil
		}
		cls := errclass.Classify(err)
		if !cls.Retryable || attempt >= cls.RetryMax {
			return err
		}
		delay := retryDelay(cls.Code, attempt+1, src)
		log.Printf("spider page src=%s pg=%d %s retry %d/%d", src.Id, pg, cls.Code, attempt+1, cls.RetryMax)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(delay):
		}
	}
}

// collectPageNWithRetry 同 collectPageWithRetry, 额外返回该页落库条数(补采回报用)。
func (e *Engine) collectPageNWithRetry(ctx context.Context, src *entity.CollectSource, pg, hours int, master, full bool) (int, error) {
	var n int
	var err error
	for attempt := 0; ; attempt++ {
		if master {
			n, err = e.collectMasterPageN(ctx, src, pg, hours, full)
		} else {
			err = e.collectSlavePage(ctx, src, pg, hours)
			n = 0
		}
		if err == nil {
			return n, nil
		}
		cls := errclass.Classify(err)
		if !cls.Retryable || attempt >= cls.RetryMax {
			return n, err
		}
		delay := retryDelay(cls.Code, attempt+1, src)
		log.Printf("spider page src=%s pg=%d %s retry %d/%d", src.Id, pg, cls.Code, attempt+1, cls.RetryMax)
		select {
		case <-ctx.Done():
			return n, ctx.Err()
		case <-time.After(delay):
		}
	}
}

func (e *Engine) collectMasterPage(ctx context.Context, src *entity.CollectSource, pg, hours int, full bool) error {
	_, err := e.collectMasterPageN(ctx, src, pg, hours, full)
	return err
}

// collectMasterPageN 同 collectMasterPage, 另返回该页落库的影片条数(补采后需要回报补到了多少)。
func (e *Engine) collectMasterPageN(ctx context.Context, src *entity.CollectSource, pg, hours int, full bool) (int, error) {
	movies := make([]entity.Movie, 0, 30)
	var plays []entity.MoviePlaySource
	if src.ResultModel == entity.ResultXML {
		vs, err := e.fetcher.XMLDetails(ctx, src, pg, hours)
		if err != nil {
			return 0, err
		}
		for _, v := range vs {
			m := xmlToMovie(v)
			movies = append(movies, *m)
			plays = append(plays, xmlPlaySources(v, src.Id, &m.Mid)...)
		}
	} else {
		ds, err := e.fetcher.JSONDetails(ctx, src, pg, hours)
		if err != nil {
			return 0, err
		}
		for _, d := range ds {
			m := toMovie(d)
			movies = append(movies, *m)
			plays = append(plays, buildPlaySources(d, src.Id, &m.Mid)...)
		}
	}
	return len(movies), e.upsertMaster(ctx, src, movies, plays, full)
}

// maxCauseLen collect_failure.cause 列宽。
const maxCauseLen = 512

// finCtx 收尾写用 ctx(脱离取消): 任务状态 / 缓存失效这类元数据动作必须
// 在优雅停机(工作 ctx 已被 SIGTERM 取消)后仍能完成 —— 否则 Redis 任务状态
// 卡在 running、应用缓存不失效、下一轮调度读不到干净状态。真正的抓取/落库
// 工作仍用原 ctx, 取消即快速中止。
func finCtx(ctx context.Context) context.Context { return context.WithoutCancel(ctx) }

// recordFailure 把页级失败落进台账。失败页不记下来的话, 内容就永久丢了, 事后也无从补。
// best-effort: 台账写失败只打日志, 绝不因台账问题影响采集主流程。
func (e *Engine) recordFailure(ctx context.Context, src *entity.CollectSource, pg, hours int, cause error) {
	if e.failures == nil {
		return
	}
	ctx = finCtx(ctx) // 台账写入必须活过停机取消: 取消导致的页失败恰恰最需要记下来补采
	// 台账只记 `[code] 短文案`；原始异常进日志（原因字典见 internal/errclass）
	msg := errclass.Format(cause)
	if len(msg) > maxCauseLen {
		msg = msg[:maxCauseLen]
	}
	if err := e.failures.Record(ctx, &entity.CollectFailure{
		SourceId: src.Id, PageNo: pg, Hours: hours, Cause: msg,
	}); err != nil {
		log.Printf("spider: 记录失败页失败 src=%s pg=%d: %v", src.Id, pg, err)
	}
}

// CollectOnePage 精确重采单页(供补采全量扫描中失败的页)。
// 与 Collect 的关键差别: **不碰影子表**(始终按普通 upsert 落库)。影子表换表是整表级动作,
// 单页重放不可能重建整张 movie_search; 所以这里只负责"把缺的那一页补回去", 而不是重跑全量。
// 返回该页落库的影片条数。
func (e *Engine) CollectOnePage(ctx context.Context, src *entity.CollectSource, pg, hours int) (int, error) {
	master := src.Grade == entity.GradeMaster
	cache.JobStart(finCtx(ctx), src.Id, src.Name, 1, hours)
	defer func() {
		if r := recover(); r != nil {
			log.Printf("spider CollectOnePage panic src=%s pg=%d: %v", src.Id, pg, r)
			cache.JobFail(finCtx(ctx), src.Id, "补采单页 panic: "+fmt.Sprint(r))
		}
	}()

	if !master {
		if err := e.collectSlavePage(ctx, src, pg, hours); err != nil {
			cache.JobIncrFailed(ctx, src.Id, 1)
			cache.JobFail(finCtx(ctx), src.Id, err.Error())
			return 0, err
		}
		cache.JobIncrDone(ctx, src.Id, 1)
		cache.JobSetState(finCtx(ctx), src.Id, cache.JobDone)
		cache.InvalidateAfterCollect(finCtx(ctx))
		return 0, nil
	}

	n, err := e.collectPageNWithRetry(ctx, src, pg, hours, true, false)
	if err != nil {
		cache.JobIncrFailed(ctx, src.Id, 1)
		cache.JobFail(finCtx(ctx), src.Id, err.Error())
		return 0, err
	}
	cache.JobIncrDone(ctx, src.Id, 1)
	cache.JobSetState(finCtx(ctx), src.Id, cache.JobDone)
	cache.InvalidateAfterCollect(finCtx(ctx))
	return n, nil
}

// upsertMaster 主站落库: 影片 + 检索(full 走影子表, 否则普通 upsert) + 多源, 事务双写; 封面 best-effort。
// 供分页全量/增量(collectMasterPage)与按片名采集(collectNamePage)复用。
func (e *Engine) upsertMaster(ctx context.Context, src *entity.CollectSource, movies []entity.Movie, plays []entity.MoviePlaySource, full bool) error {
	if len(movies) == 0 {
		return nil
	}
	e.backfillPid(ctx, movies)
	// 图片同步: 下载封面到本地, 把 cover 改写为本地 URL(写库前完成, 列表/详情即用本地图)
	var fileRows []entity.FileInfo
	if src.SyncPictures && e.blob != nil {
		fileRows = e.downloadCovers(ctx, movies)
	}
	searchRows := make([]entity.MovieSearch, 0, len(movies))
	for i := range movies {
		searchRows = append(searchRows, *domain.ProjectMovieToSearch(&movies[i]))
	}
	err := e.tx.WithinTx(ctx, func(ctx context.Context) error {
		if err := e.movie.BatchUpsert(ctx, movies); err != nil {
			return err
		}
		if full {
			if err := e.search.ShadowWrite(ctx, searchRows); err != nil {
				return err
			}
		} else if err := e.search.BatchUpsert(ctx, searchRows); err != nil {
			return err
		}
		return e.play.UpsertBatch(ctx, plays)
	})
	if err != nil {
		return err
	}
	for i := range fileRows {
		_ = e.files.Create(ctx, &fileRows[i]) // 图片元数据 best-effort
	}
	return nil
}

// backfillPid 给 pid=0 的影片按 category 表回填父分类 id: cid 是子分类时 pid=父顶级 id
// (XML 源不回传 type_pid, maccms XML 路径恒写 pid=0); cid 是顶级分类(直挂)则保持 pid=0,
// 读取侧统一按 (pid=X OR cid=X) 口径兜底, 两种写法都能被一级分类列表/计数命中。
// 分类表几十行, 每批落库前现查一次; 查失败按原样落库(不阻塞采集, 与封面下载同级 best-effort)。
func (e *Engine) backfillPid(ctx context.Context, movies []entity.Movie) {
	need := false
	for i := range movies {
		if movies[i].Pid == 0 && movies[i].Cid > 0 {
			need = true
			break
		}
	}
	if !need {
		return
	}
	cats, err := e.category.All(ctx)
	if err != nil {
		log.Printf("spider: 回填 pid 查分类失败(本批按原样落库): %v", err)
		return
	}
	parent := make(map[int64]int64, len(cats))
	for _, c := range cats {
		if c.Pid != 0 {
			parent[c.Id] = c.Pid
		}
	}
	for i := range movies {
		if movies[i].Pid == 0 && movies[i].Cid > 0 {
			if p, ok := parent[movies[i].Cid]; ok {
				movies[i].Pid = p
			}
		}
	}
}

func (e *Engine) collectSlavePage(ctx context.Context, src *entity.CollectSource, pg, hours int) error {
	var plays []entity.MoviePlaySource
	if src.ResultModel == entity.ResultXML {
		vs, err := e.fetcher.XMLDetails(ctx, src, pg, hours)
		if err != nil {
			return err
		}
		for _, v := range vs {
			plays = append(plays, xmlPlaySources(v, src.Id, nil)...)
		}
	} else {
		ds, err := e.fetcher.JSONDetails(ctx, src, pg, hours)
		if err != nil {
			return err
		}
		for _, d := range ds {
			plays = append(plays, buildPlaySources(d, src.Id, nil)...)
		}
	}
	return e.play.UpsertBatch(ctx, plays)
}

// SearchHit 按片名搜索的单条预览(只读, 不落库): 供新增页展示"某源有哪些匹配影片及集数"。
type SearchHit struct {
	SourceVodID int64  `json:"sourceVodId"`
	Name        string `json:"name"`
	// Alias 别名串(vod_sub，源站「/」分隔的别名表，如「阿凡达2 / 阿凡达2：水之道 / Avatar 2」)。
	// 相关性判定要一起看它: 源站常按别名命中(搜「Avatar」命中「阿凡达2」)。
	Alias    string `json:"alias,omitempty"`
	Year     int    `json:"year"`
	TypeName string `json:"typeName"`
	Remarks  string `json:"remarks"`
	Cover    string `json:"cover"`
	Episodes int    `json:"episodes"` // 该源该片最长线路集数
}

// maxSearchPages 按片名采集最多翻几页(搜索结果通常 1 页, 留余量兜底)。
const maxSearchPages = 3

// SearchPreview 按片名搜索单个源, 返回匹配影片预览(只读, 不落库)。供新增页"搜索站点影片信息"。
func (e *Engine) SearchPreview(ctx context.Context, src *entity.CollectSource, wd string) ([]SearchHit, error) {
	var hits []SearchHit
	if src.ResultModel == entity.ResultXML {
		vs, err := e.fetcher.SearchXMLDetails(ctx, src, wd, 1)
		if err != nil {
			return nil, err
		}
		for _, v := range vs {
			hits = append(hits, SearchHit{
				SourceVodID: v.ID, Name: v.Name.Text, Year: parseYear(v.Year, v.Year),
				TypeName: v.Type, Remarks: v.Note.Text, Cover: v.Pic, Episodes: xmlEpisodeCount(v),
			})
		}
		if err := checkSearchRelevance(hits, wd); err != nil {
			return nil, err
		}
		return hits, nil
	}
	ds, err := e.fetcher.SearchJSONDetails(ctx, src, wd, 1)
	if err != nil {
		return nil, err
	}
	for _, d := range ds {
		hits = append(hits, SearchHit{
			SourceVodID: int64(d.VodID), Name: d.VodName, Alias: d.VodSub,
			Year:     parseYear(d.VodPubDate, string(d.VodYear)),
			TypeName: d.TypeName, Remarks: d.VodRemarks, Cover: d.VodPic, Episodes: jsonEpisodeCount(d),
		})
	}
	if err := checkSearchRelevance(hits, wd); err != nil {
		return nil, err
	}
	return hits, nil
}

// checkSearchRelevance 有的源(如最大源 api.zuidapi.com)忽略 wd 参数, 无论搜什么词都回
// 「最新更新」第一页。若返回的候选里没有一个名字与关键字沾边, 就不把它当搜索结果展示/采集。
func checkSearchRelevance(hits []SearchHit, keyword string) error {
	if len(hits) == 0 || anyHitNamesKeyword(hits, keyword) {
		return nil
	}
	return fmt.Errorf("按名搜索失败: 该源不按关键字搜索（返回的是最新更新列表，不支持按名采集）")
}

// anyHitNamesKeyword 候选中是否存在与关键字「相关」的名字(归一化后互相包含, 或完全相等)。
// 用于识别「源不认 wd、返回最新列表」的假搜索结果: 例如搜「现在就出发」返回 20 部毫不相干的片。
//
// ⚠ 别名(vod_sub) 也算相关: 源站按别名命中很常见 —— 实测 lz 搜「Avatar」回的是
// 「阿凡达2：水之道」(vod_sub = "阿凡达2 / 阿凡达2：水之道 / Avatar 2")，只看片名会把它
// 误判成「该源不按关键字搜索」(2026-12-23 审查发现)。
func anyHitNamesKeyword(hits []SearchHit, keyword string) bool {
	raw := strings.TrimSpace(keyword)
	if raw == "" {
		return true
	}
	kw := domain.NormalizeName(raw)
	kwLower := strings.ToLower(raw)
	for _, h := range hits {
		if n := domain.NormalizeName(h.Name); n != "" {
			if n == kw || (kw != "" && (strings.Contains(n, kw) || strings.Contains(kw, n))) {
				return true
			}
		}
		if h.Alias != "" && strings.Contains(strings.ToLower(h.Alias), kwLower) {
			return true
		}
	}
	return false
}

// CollectByName 按片名采集单个源: 主站建/更新影片(非影子表, 增量式), 补充源按 match_key 挂源。
// 返回采集到的影片条数; 采到内容后失效内容缓存让前台即时可见。
func (e *Engine) CollectByName(ctx context.Context, src *entity.CollectSource, wd string) (int, error) {
	master := src.Grade == entity.GradeMaster
	total := 0
	for pg := 1; pg <= maxSearchPages; pg++ {
		n, err := e.collectNamePage(ctx, src, wd, pg, master)
		if err != nil {
			if pg == 1 {
				return total, err
			}
			break // 后续页失败不致命, 已采的算数
		}
		total += n
		if n == 0 {
			break // 无更多结果
		}
	}
	if total > 0 {
		cache.InvalidateAfterCollect(finCtx(ctx))
	}
	return total, nil
}

// joinIds 把 vodId 列表拼成 maccms ids 参数(逗号分隔, 跳过非正数)。
func joinIds(ids []int64) string {
	parts := make([]string, 0, len(ids))
	for _, id := range ids {
		if id > 0 {
			parts = append(parts, strconv.FormatInt(id, 10))
		}
	}
	return strings.Join(parts, ",")
}

// CollectByIds 按 vodId 精确采集单个源指定影片(解决同名多版本: 名搜出候选后锁定具体那部)。
// 主站走 upsertMaster(full=false, 建/更新影片并挂源), 补充源仅 play.UpsertBatch(按 match_key 挂源)。
// 返回采集到的影片条数 + 集数合计(每部按其最长线路的集数计, 与 SearchHit.Episodes 同口径);
// 采到内容后失效内容缓存让前台即时可见。
// PlayIDsBySite 取该源源行 id + 最大 id（删除上界，防"删完又重采"竞态）。
func (e *Engine) PlayIDsBySite(ctx context.Context, siteId string) ([]int64, int64, error) {
	return e.play.PlayIDsBySite(ctx, siteId)
}

// DeletePlayBySiteUpTo 同步删该源 <= maxID 的源行。
func (e *Engine) DeletePlayBySiteUpTo(ctx context.Context, siteId string, maxID int64) (int64, error) {
	return e.play.DeletePlayBySiteUpTo(ctx, siteId, maxID)
}

// DeleteEpidByRowIDs 按源行 id 分批删派生表（走 uk_row_ep）。
func (e *Engine) DeleteEpidByRowIDs(ctx context.Context, rowIDs []int64) (int64, error) {
	return e.play.DeleteEpidByRowIDs(ctx, rowIDs)
}

func (e *Engine) CollectByIds(ctx context.Context, src *entity.CollectSource, ids []int64) (films int, episodes int, err error) {
	idsStr := joinIds(ids)
	if idsStr == "" {
		return 0, 0, nil
	}
	master := src.Grade == entity.GradeMaster
	if master {
		movies := make([]entity.Movie, 0, len(ids))
		var plays []entity.MoviePlaySource
		if src.ResultModel == entity.ResultXML {
			vs, err := e.fetcher.IdsXMLDetails(ctx, src, idsStr)
			if err != nil {
				return 0, 0, err
			}
			for _, v := range vs {
				m := xmlToMovie(v)
				movies = append(movies, *m)
				plays = append(plays, xmlPlaySources(v, src.Id, &m.Mid)...)
				episodes += xmlEpisodeCount(v)
			}
		} else {
			ds, err := e.fetcher.IdsJSONDetails(ctx, src, idsStr)
			if err != nil {
				return 0, 0, err
			}
			for _, d := range ds {
				m := toMovie(d)
				movies = append(movies, *m)
				plays = append(plays, buildPlaySources(d, src.Id, &m.Mid)...)
				episodes += jsonEpisodeCount(d)
			}
		}
		films = len(movies)
		if err := e.upsertMaster(ctx, src, movies, plays, false); err != nil {
			return 0, 0, err
		}
	} else {
		// 补充源: 仅按 match_key 挂播放源(挂到已存在的影片上)
		var plays []entity.MoviePlaySource
		if src.ResultModel == entity.ResultXML {
			vs, err := e.fetcher.IdsXMLDetails(ctx, src, idsStr)
			if err != nil {
				return 0, 0, err
			}
			films = len(vs)
			for _, v := range vs {
				plays = append(plays, xmlPlaySources(v, src.Id, nil)...)
				episodes += xmlEpisodeCount(v)
			}
		} else {
			ds, err := e.fetcher.IdsJSONDetails(ctx, src, idsStr)
			if err != nil {
				return 0, 0, err
			}
			films = len(ds)
			for _, d := range ds {
				plays = append(plays, buildPlaySources(d, src.Id, nil)...)
				episodes += jsonEpisodeCount(d)
			}
		}
		if len(plays) > 0 {
			if err := e.play.UpsertBatch(ctx, plays); err != nil {
				return 0, 0, err
			}
		}
	}
	if films > 0 {
		cache.InvalidateAfterCollect(finCtx(ctx))
	}
	return films, episodes, nil
}

// collectNamePage 按片名采集一页(主站建影片+挂源; 补充源仅按 match_key 挂源), 返回该页影片数。
func (e *Engine) collectNamePage(ctx context.Context, src *entity.CollectSource, wd string, pg int, master bool) (int, error) {
	if master {
		movies := make([]entity.Movie, 0, 30)
		var plays []entity.MoviePlaySource
		if src.ResultModel == entity.ResultXML {
			vs, err := e.fetcher.SearchXMLDetails(ctx, src, wd, pg)
			if err != nil {
				return 0, err
			}
			for _, v := range vs {
				m := xmlToMovie(v)
				movies = append(movies, *m)
				plays = append(plays, xmlPlaySources(v, src.Id, &m.Mid)...)
			}
		} else {
			ds, err := e.fetcher.SearchJSONDetails(ctx, src, wd, pg)
			if err != nil {
				return 0, err
			}
			for _, d := range ds {
				m := toMovie(d)
				movies = append(movies, *m)
				plays = append(plays, buildPlaySources(d, src.Id, &m.Mid)...)
			}
		}
		return len(movies), e.upsertMaster(ctx, src, movies, plays, false)
	}
	// 补充源: 仅按 match_key 挂播放源(挂到已存在的影片上)
	var plays []entity.MoviePlaySource
	n := 0
	if src.ResultModel == entity.ResultXML {
		vs, err := e.fetcher.SearchXMLDetails(ctx, src, wd, pg)
		if err != nil {
			return 0, err
		}
		n = len(vs)
		for _, v := range vs {
			plays = append(plays, xmlPlaySources(v, src.Id, nil)...)
		}
	} else {
		ds, err := e.fetcher.SearchJSONDetails(ctx, src, wd, pg)
		if err != nil {
			return 0, err
		}
		n = len(ds)
		for _, d := range ds {
			plays = append(plays, buildPlaySources(d, src.Id, nil)...)
		}
	}
	if len(plays) == 0 {
		return n, nil
	}
	return n, e.play.UpsertBatch(ctx, plays)
}

// downloadCovers 并发下载封面到 BlobStore, 改写 movies[i].Cover 为本地 URL, 返回 files 元数据行。
func (e *Engine) downloadCovers(ctx context.Context, movies []entity.Movie) []entity.FileInfo {
	type job struct{ i int }
	jobs := make(chan job, len(movies))
	for i := range movies {
		if movies[i].Cover != "" {
			jobs <- job{i}
		}
	}
	close(jobs)
	rows := make([]entity.FileInfo, len(movies))
	ok := make([]bool, len(movies))
	var wg sync.WaitGroup
	workers := 8
	wg.Add(workers)
	for w := 0; w < workers; w++ {
		go func() {
			defer wg.Done()
			for j := range jobs {
				m := &movies[j.i]
				ext := coverExt(m.Cover)
				key := "poster/" + strconv.FormatInt(m.Mid, 10) + ext
				localURL, err := e.blob.SaveFromURL(ctx, key, m.Cover)
				if err != nil {
					continue
				}
				rows[j.i] = entity.FileInfo{
					Link: localURL, ObjectKey: key, RelevanceId: m.Mid,
					Type: entity.FileTypeCover, FileType: strings.TrimPrefix(ext, "."),
				}
				ok[j.i] = true
				m.Cover = localURL
			}
		}()
	}
	wg.Wait()
	out := make([]entity.FileInfo, 0)
	for i := range rows {
		if ok[i] {
			out = append(out, rows[i])
		}
	}
	return out
}

// CoverCategories 重新采集并覆盖分类(后台"分类覆盖"用)。
func (e *Engine) CoverCategories(ctx context.Context, src *entity.CollectSource) error {
	cl, err := e.fetcher.Categories(ctx, src)
	if err != nil {
		return err
	}
	if len(cl) == 0 {
		return nil
	}
	if err := e.category.BatchUpsert(ctx, parseCategories(cl)); err != nil {
		return err
	}
	cache.InvalidateCategory(finCtx(ctx))
	return nil
}

// Zero 清空全部影片数据(详情/检索/多源), 并失效缓存。分类保留。
func (e *Engine) Zero(ctx context.Context) error {
	if err := e.search.Truncate(ctx); err != nil {
		return err
	}
	if err := e.movie.Truncate(ctx); err != nil {
		return err
	}
	if err := e.play.Truncate(ctx); err != nil {
		return err
	}
	cache.InvalidateAfterCollect(finCtx(ctx))
	return nil
}

func coverExt(u string) string {
	ext := strings.ToLower(path.Ext(u))
	switch ext {
	case ".jpg", ".jpeg", ".png", ".webp", ".gif":
		return ext
	default:
		return ".jpg"
	}
}
