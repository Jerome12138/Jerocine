package service

// 豆瓣 ID / 评分：手工刷新 + 每周定时同步（2026-11-25）
//
// 手工：管理端影片详情页可改片名搜索、从候选中挑一条写入（db_id_src=2）。
// 定时：每周一 04:00 刷新 ①近半年更新过的片 ②有 db_id 但无评分的历史欠账（每天限量）。
//
// 速率：豆瓣接口吃限速，任务单线程跑、每次请求前在 **3~5s 随机**（固定节拍容易被风控），
// 靠"每周跑一批"消化，不在一次运行里跑满。

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"sync"
	"sync/atomic"
	"time"

	"server/internal/cache"
	"server/internal/domain/repository"
	"server/internal/douban"
	"server/internal/taskcenter"
)

// manualDouban 手工刷新用的客户端（低频，包级单例即可）。
var manualDouban = douban.New()

// doubanBatchCancel 当前批次的取消句柄（有批次在跑时非 nil）。
// 让"中途停止"成为可能：之前批次用 context.WithoutCancel 脱离请求后，外部没有任何手段叫停，
// 只能重启容器（2026-11-26 对端全量 400 时白跑两小时才发现）。
//
// 加锁：写方是 goroutine 的 defer、读方是 HTTP handler，裸变量是 data race；
// 且旧批次的 defer 可能把新批次刚设的句柄置 nil。
var doubanBatchCancel context.CancelFunc

// setDoubanBatchCancel 设置取消句柄并返回"代际号"（复用 doubanBatchMu：写方是 goroutine、读方是 HTTP handler）。
func setDoubanBatchCancel(c context.CancelFunc) int64 {
	doubanBatchMu.Lock()
	defer doubanBatchMu.Unlock()
	doubanBatchCancel = c
	doubanBatchGen++
	return doubanBatchGen
}

// clearDoubanBatchCancel 只清**自己那一代**的句柄，避免旧批次的 defer 清掉新批次的句柄。
func clearDoubanBatchCancel(gen int64) {
	doubanBatchMu.Lock()
	defer doubanBatchMu.Unlock()
	if doubanBatchGen == gen {
		doubanBatchCancel = nil
	}
}

// doubanMaxConsecutiveFail uint 连续失败达到该值即中止整批：
// 对端整段封禁/限流时（2026-11-26 实测 rexxar 全量 400），不熔断就要白跑两小时。
const doubanMaxConsecutiveFail = 5

// StopDoubanBatch 中止当前正在跑的豆瓣批次（评分同步 / 欠账补查）。
// 返回是否有批次被叫停（false = 当前没有批次在跑）。
func (s *FilmService) StopDoubanBatch() bool {
	doubanBatchMu.Lock()
	cancel := doubanBatchCancel
	doubanBatchMu.Unlock()
	if cancel == nil {
		return false
	}
	cancel()
	log.Printf("[douban] 已请求中止当前批次")
	return true
}

// ---- 暂停 / 继续（2026-11-26 用户要求）----
//
// 为什么内置任务原本不支持暂停：采集轮次有"页边界"这个天然检查点，内置任务没有。
// 豆瓣批次是"逐部处理"的长任务，这里把**每部之间**做成检查点：
//   · PauseDoubanBatch 只置标记，循环在下一部之前停下并等待（不中断进行中的那一部）；
//   · 游标落 Redis（v1:douban:cursor:<task>）：暂停/进程重启后能从"第几部"继续，
//     而不是从头再来（欠账补查 2.8 万部，重来一次就是 30 小时）。

var doubanBatchPaused atomic.Bool

// PauseDoubanBatch 请求暂停当前批次。true=有批次在跑（会在下一部之前停下）。
func (s *FilmService) PauseDoubanBatch() bool {
	if !doubanBatchBusy.Load() {
		return false
	}
	doubanBatchPaused.Store(true)
	log.Printf("[douban] 已请求暂停当前批次")
	return true
}

// DoubanPaused 当前豆瓣批次是否处于暂停态（发版前"安静点"判断用）。
func (s *FilmService) DoubanPaused() bool { return doubanBatchPaused.Load() }

// ResumeDoubanBatch 继续已暂停的批次。
func (s *FilmService) ResumeDoubanBatch() bool {
	if !doubanBatchBusy.Load() || !doubanBatchPaused.Load() {
		return false
	}
	doubanBatchPaused.Store(false)
	log.Printf("[douban] 已继续当前批次")
	return true
}

// waitIfDoubanPaused 每部之前调用：暂停时把进度标成 paused 并原地等待，继续后返回。
// ctx 取消（服务停机/停止）则返回 false，调用方收尾退出。
func waitIfDoubanPaused(ctx context.Context) bool {
	if !doubanBatchPaused.Load() {
		return true
	}
	setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.State = "paused" })
	for doubanBatchPaused.Load() {
		select {
		case <-ctx.Done():
			return false
		case <-time.After(time.Second):
		}
	}
	setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.State = "running" })
	return true
}

// ---- 游标（断点续跑）----

// doubanCursor 批次断点。total 用于校验"片单没变"，变了就从头开始（宁缺勿错）。
type doubanCursor struct {
	Task   string `json:"task"`
	Total  int    `json:"total"`
	Done   int    `json:"done"`
	Upd    int    `json:"updated"`
	NoSc   int    `json:"noScore"`
	Failed int    `json:"failed"`
}

const doubanCursorPrefix = "v1:douban:cursor:"

// 补查的"扫描游标"（mid 位置）与轮次：每批从上次位置往后扫，扫到头回绕。
// 目的：db_score=0 的片补完仍是 0（豆瓣没分），若每次从最新处取 2000，就会永远重复同一段。
const (
	doubanScanCursorKey = "v1:douban:scan:backfill"
	doubanScanRoundKey  = "v1:douban:scan:backfill:round"
	// 当前一轮里的第几批：用户只关心"跑到第几批"，轮次对使用没有意义
	doubanScanBatchKey = "v1:douban:scan:backfill:batch"
)

func loadDoubanScanCursor(ctx context.Context) (int64, int) {
	rdb := cache.CoordClient()
	if rdb == nil {
		return 0, 0
	}
	mid, _ := rdb.Get(ctx, doubanScanCursorKey).Int64()
	round, _ := rdb.Get(ctx, doubanScanRoundKey).Int()
	return mid, round
}

func loadDoubanScanBatch(ctx context.Context) int {
	if rdb := cache.CoordClient(); rdb != nil {
		n, _ := rdb.Get(ctx, doubanScanBatchKey).Int()
		return n
	}
	return 0
}

func saveDoubanScanBatch(ctx context.Context, n int) {
	if rdb := cache.CoordClient(); rdb != nil {
		rdb.Set(ctx, doubanScanBatchKey, n, 0)
	}
}

func saveDoubanScanCursor(ctx context.Context, mid int64, round int) {
	if rdb := cache.CoordClient(); rdb != nil {
		rdb.Set(ctx, doubanScanCursorKey, mid, 0)
		rdb.Set(ctx, doubanScanRoundKey, round, 0)
	}
}

func saveDoubanCursor(ctx context.Context, c doubanCursor) {
	if rdb := cache.CoordClient(); rdb != nil {
		b, _ := json.Marshal(c)
		rdb.Set(ctx, doubanCursorPrefix+c.Task, b, 7*24*time.Hour)
	}
}

func loadDoubanCursor(ctx context.Context, task string) (doubanCursor, bool) {
	rdb := cache.CoordClient()
	if rdb == nil {
		return doubanCursor{}, false
	}
	raw, err := rdb.Get(ctx, doubanCursorPrefix+task).Bytes()
	if err != nil {
		return doubanCursor{}, false
	}
	var c doubanCursor
	if json.Unmarshal(raw, &c) != nil {
		return doubanCursor{}, false
	}
	return c, true
}

func clearDoubanCursor(ctx context.Context, task string) {
	if rdb := cache.CoordClient(); rdb != nil {
		rdb.Del(ctx, doubanCursorPrefix+task)
	}
}

// scoreSyncClient 定时同步用的客户端（3~5s 随机间隔）。
var scoreSyncClient = func() *douban.Client {
	c := douban.New()
	c.SetJitter(DoubanJitterFor(doubanDefaultIntervalMs))
	return c
}()

const (
	// doubanDefaultIntervalMs 默认单次间隔（毫秒）。2026-11-26 实测：3~5s（≈0.25rps）连续跑 ~50 次
	// 后服务器 IP 即被豆瓣封（400 subject_ip_rate_limit），而同接口从非机房 IP 正常 ⇒ 机房 IP 额度很低。
	// 默认降到 10s（≈360 次/小时），并允许在任务中心「接口间隔」里调（真正生效，见 RunDefinition）。
	doubanDefaultIntervalMs = 10_000
	// doubanMinIntervalMs 下限：再快就是自寻封禁
	doubanMinIntervalMs = 3_000
)

// DoubanJitterFor 把配置的间隔（毫秒）折成 ±20% 抖动区间；低于下限按 3s 处理。
// 抽成纯函数：任务中心改「接口间隔」后由 RunDefinition 调它，单测可直接验边界。
func DoubanJitterFor(intervalMs int) (min, max time.Duration) {
	if intervalMs < doubanMinIntervalMs {
		intervalMs = doubanMinIntervalMs
	}
	d := time.Duration(intervalMs) * time.Millisecond
	return d * 8 / 10, d * 12 / 10
}

// SetDoubanJitter 让任务中心配置的「接口间隔」真正生效（此前这个字段只存库不生效）。
func (s *FilmService) SetDoubanJitter(intervalMs int) {
	min, max := DoubanJitterFor(intervalMs)
	scoreSyncClient.SetJitter(min, max)
}

const (
	// doubanSyncLimit 每轮刷新的上限（近半年按上线日期实测 ~1.8k，留足余量）
	doubanSyncLimit = 4000
	// doubanSyncWindow 近本年的判定窗口（按 movie.pub_date，上线日期）
	doubanSyncWindow = -180 * 24 * time.Hour
)

// DoubanRefreshResult 手工刷新的结果（前端直接展示）。
type DoubanRefreshResult struct {
	Mid     int64   `json:"mid"`
	DbId    int64   `json:"dbId"`
	DbScore float64 `json:"dbScore"`
	Votes   int     `json:"votes"`
	Title   string  `json:"title"`
	Year    int     `json:"year"`
	Warning string  `json:"warning,omitempty"`
}

// FilmBrief 轻量片名/年份（豆瓣候选默认关键字用）。
type FilmBrief struct {
	Name string `json:"name"`
	Year int    `json:"year"`
}

func (s *FilmService) FilmBrief(ctx context.Context, mid int64) (FilmBrief, error) {
	m, err := s.movie.GetByMid(ctx, mid)
	if err != nil {
		return FilmBrief{}, err
	}
	return FilmBrief{Name: m.Name, Year: m.Year}, nil
}

// SearchDoubanCandidates 按片名取豆瓣候选（管理端弹窗里可改片名重搜）。
func (s *FilmService) SearchDoubanCandidates(ctx context.Context, name string) ([]douban.Suggestion, error) {
	if len([]rune(name)) < 1 {
		return nil, fmt.Errorf("片名不能为空")
	}
	return manualDouban.Suggest(ctx, name)
}

// RefreshFilmDouban 写回豆瓣 id/评分。
//   - dbId > 0：直接用用户选中的条目（不再自动匹配）；
//   - dbId = 0：按片名自动匹配（宁缺勿错）。
func (s *FilmService) RefreshFilmDouban(ctx context.Context, mid int64, dbId int64) (DoubanRefreshResult, error) {
	var out DoubanRefreshResult
	m, err := s.movie.GetByMid(ctx, mid)
	if err != nil {
		return out, err
	}

	useId := dbId
	title, year := m.Name, m.Year
	if useId <= 0 {
		sugg, serr := manualDouban.Suggest(ctx, m.Name)
		if serr != nil {
			return out, fmt.Errorf("豆瓣搜索失败: %w", serr)
		}
		best, ok := douban.PickSuggestion(sugg, m.Name, m.Year)
		if !ok {
			return out, fmt.Errorf("豆瓣未找到匹配条目（片名「%s」年份 %d）：宁可不写，也不猜", m.Name, m.Year)
		}
		useId, title, year = best.Id, best.Title, best.Year
	}

	score, votes, rerr := manualDouban.SubjectRating(ctx, useId)
	warn := ""
	if rerr != nil {
		// 拿到 id 本身就有价值（集标识等依赖它），评分拿不到只提示不失败
		warn = "评分获取失败：" + rerr.Error()
	}
	if err := s.movie.SetDouban(ctx, mid, useId, score); err != nil {
		return out, err
	}
	return DoubanRefreshResult{
		Mid: mid, DbId: useId, DbScore: score, Votes: votes,
		Title: title, Year: year, Warning: warn,
	}, nil
}

// StartDoubanScoreSync 每周一 **03:00** 自动刷新豆瓣评分（进程内定时器）。
func (s *FilmService) StartDoubanScoreSync(ctx context.Context) {
	go func() {
		for {
			next := nextMonday3am(time.Now())
			log.Printf("[douban-sync] 下次评分同步：%s", next.Format("2006-01-02 15:04"))
			select {
			case <-ctx.Done():
				return
			case <-time.After(time.Until(next)):
			}
			s.RunDoubanScoreSync(ctx)
		}
	}()
}

// nextMonday3am 下一个周一 03:00（本地时区；今天还没到点则算今天）。
func nextMonday3am(now time.Time) time.Time {
	t := time.Date(now.Year(), now.Month(), now.Day(), 3, 0, 0, 0, now.Location())
	for t.Weekday() != time.Monday || !t.After(now) {
		t = t.AddDate(0, 0, 1)
	}
	return t
}

// RunDoubanScoreSync 执行一轮同步：
// 按**影片上线日期**（movie.pub_date）取近半年、且已有豆瓣 id 的片，刷新评分。
//
// 为什么不再补"有 id 无评分"的历史欠账：实测那批 2.7 万条里绝大多数是半年前的老片，
// 豆瓣本来就没有评分，反复查只是浪费请求。
func (s *FilmService) RunDoubanScoreSync(ctx context.Context) {
	if !doubanBatchBusy.CompareAndSwap(false, true) {
		log.Printf("[douban-sync] 已有豆瓣刷分任务在跑，本轮跳过")
		return
	}
	defer doubanBatchBusy.Store(false)
	s.runDoubanScoreSyncLocked(ctx)
}

// RunDoubanScoreSyncOnce 同步跑一轮"近半年评分同步"（供统一任务中心调度调用）。
// 已被占用时直接返回错误（单飞），不阻塞等待。
func (s *FilmService) RunDoubanScoreSyncOnce(ctx context.Context) error {
	if !doubanBatchBusy.CompareAndSwap(false, true) {
		return fmt.Errorf("%w：豆瓣批次", taskcenter.ErrAlreadyRunning)
	}
	defer doubanBatchBusy.Store(false)
	s.runDoubanScoreSyncLocked(ctx)
	return nil
}

// StartDoubanScoreSyncOnce 手动触发一次"近半年评分同步"（异步，供任务中心"立即执行"用）。
func (s *FilmService) StartDoubanScoreSyncOnce(ctx context.Context) error {
	if !doubanBatchBusy.CompareAndSwap(false, true) {
		return fmt.Errorf("%w：豆瓣批次", taskcenter.ErrAlreadyRunning)
	}
	// 脱离请求 ctx（页面关掉也要跑完），但**保留一个可取消的句柄**供"中途停止"用
	bg, cancel := context.WithCancel(context.WithoutCancel(ctx))
	gen := setDoubanBatchCancel(cancel)
	go func() {
		defer doubanBatchBusy.Store(false)
		defer func() { clearDoubanBatchCancel(gen); cancel() }()
		s.runDoubanScoreSyncLocked(bg)
	}()
	return nil
}

// runDoubanScoreSyncLocked 调用方必须已持有 doubanBatchBusy。
func (s *FilmService) runDoubanScoreSyncLocked(ctx context.Context) {
	start := time.Now()
	setDoubanBatchProgress(func(p *DoubanBatchProgress) {
		*p = DoubanBatchProgress{
			State: "running", Task: "douban_score",
			StartedAt: start.UnixMilli(), Message: "开始刷新近半年评分",
		}
	})
	from := time.Now().Add(doubanSyncWindow).Format("2006-01")
	targets, err := s.movie.ListDoubanSyncTargets(ctx, from, doubanSyncLimit)
	if err != nil {
		log.Printf("[douban-sync] 取片单失败: %v", err)
		return
	}

	total := len(targets)
	updated, noScore, failed := 0, 0, 0
	consecutiveFail := 0 // 连续失败计数（成功即清零，用于熔断）
	// 断点续跑（与补查同构）：片单总数一致才继续，否则从头
	done := 0
	if c, ok := loadDoubanCursor(ctx, "douban_score"); ok && c.Total == total && c.Done < c.Total {
		done = c.Done
		updated, noScore, failed = c.Upd, c.NoSc, c.Failed
		setDoubanBatchProgress(func(p *DoubanBatchProgress) {
			p.Done, p.Updated, p.NoScore, p.Failed = c.Done, c.Upd, c.NoSc, c.Failed
		})
		log.Printf("[douban-sync] 从断点继续：%d/%d（更新 %d）", done, total, c.Upd)
	}
	// 拿到片单才知道总数：补上 Total，让列表能显示进度（此前一直是空进度）
	setDoubanBatchProgress(func(p *DoubanBatchProgress) {
		p.Total, p.Done = total, 0
	})
	log.Printf("[douban-sync] 开始：上线月份 ≥ %s 共 %d 部", from, total)

	for i, t := range targets {
		if i < done {
			continue // 断点之前的已处理过
		}
		if !waitIfDoubanPaused(ctx) { // 暂停时在此等待；停止/停机则退出
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.State = "failed"
				p.Message = fmt.Sprintf("已取消，进度 %d/%d", i, total)
			})
			return
		}
		// 断点：记"已处理完 i 部"（当前这一部若中途失败/停机，下次会重做 —— 幂等）
		saveDoubanCursor(ctx, doubanCursor{Task: "douban_score", Total: total,
			Done: i, Upd: updated, NoSc: noScore, Failed: failed})
		if ctx.Err() != nil {
			log.Printf("[douban-sync] 已取消，进度 %d/%d（更新 %d）", i, total, updated)
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.State = "failed"
				p.Message = fmt.Sprintf("已取消，进度 %d/%d", i, total)
			})
			return
		}
		score, _, err := scoreSyncClient.SubjectRating(ctx, t.DbId)
		switch {
		case err != nil:
			failed++
			consecutiveFail++
			// 每部都刷新 Done/UpdatedAt：观察者靠 UpdatedAt 判"停滞"，不刷新会把正常批次误判成卡死
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.Done, p.Failed = i+1, failed
			})
			if failed%50 == 1 {
				log.Printf("[douban-sync] 取评分失败(mid=%d id=%d): %v", t.Mid, t.DbId, err)
			}
			if consecutiveFail >= doubanMaxConsecutiveFail {
				// 对端整段封禁/限流时不要白跑整批（2026-11-26 实测 rexxar 全量 400）
				log.Printf("[douban-sync] 连续失败 %d 次，已中止（疑似被限流/风控）: 进度 %d/%d；游标保留，续跑将从 %d 部之后继续（这几部不再重试）",
					consecutiveFail, i, total, i+1)
				setDoubanBatchProgress(func(p *DoubanBatchProgress) {
					p.State = "failed"
					p.Message = fmt.Sprintf("连续失败 %d 次已中止（疑似被豆瓣限流），进度 %d/%d", consecutiveFail, i, total)
				})
				return
			}
			continue
		case score <= 0:
			// 豆瓣确实没分（新片/冷门）：跳过，但**算一次正常推进**
			noScore++
			consecutiveFail = 0
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.Done, p.NoScore = i+1, noScore
			})
			continue
		}
		consecutiveFail = 0
		if uerr := s.movie.UpdateDbScore(ctx, t.Mid, score); uerr != nil {
			failed++
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.Done, p.Failed = i+1, failed
			})
			continue
		}
		updated++
		setDoubanBatchProgress(func(p *DoubanBatchProgress) {
			p.Done, p.Updated = i+1, updated
		})
		if (i+1)%100 == 0 {
			log.Printf("[douban-sync] 进度 %d/%d 更新=%d 无评分=%d 失败=%d", i+1, total, updated, noScore, failed)
		}
	}
	// 终态：不置 done 的话列表会永远显示"运行中"，观察者也永远等不到结果（2026-11-26 审查发现）
	setDoubanBatchProgress(func(p *DoubanBatchProgress) {
		p.State = "done"
		p.Message = fmt.Sprintf("完成：目标 %d，更新 %d，豆瓣无评分 %d，失败 %d（耗时 %s）",
			total, updated, noScore, failed, time.Since(start).Round(time.Second))
	})
	log.Printf("[douban-sync] 完成：目标 %d，更新 %d，豆瓣无评分 %d，失败 %d，耗时 %s",
		total, updated, noScore, failed, time.Since(start).Round(time.Second))
	clearDoubanCursor(context.WithoutCancel(ctx), "douban_score")
}

// ---------------------------------------------------------------------------
// 豆瓣评分欠账补查（有 db_id 无评分）
//
// 定位：**默认不启用**（不注册定时器），只支持手动触发；等任务中心落地后注册为
// `builtin:douban_backfill`（enabled=false）。
// 与每周同步共用一把单飞锁，避免两条链路同时打豆瓣。
// ---------------------------------------------------------------------------

// doubanBackfillDefaultLimit 单次补查上限（3~5s/条 → 2000 条约 2~3 小时）
const doubanBackfillDefaultLimit = 2000

// DoubanBatchProgress 豆瓣批量刷分的进度快照。
type DoubanBatchProgress struct {
	State string `json:"state"` // idle / running / done / failed
	// Task 当前在跑的是哪个豆瓣任务（douban_score / douban_backfill）——两条任务共用一把单飞锁，
	// 列表据此把进度归到正确的那一行。
	Task    string `json:"task"`
	Total   int    `json:"total"`
	Done    int    `json:"done"`
	Updated int    `json:"updated"`
	NoScore int    `json:"noScore"`
	Failed  int    `json:"failed"`
	Message string `json:"message"`
	// Round 补查的第几轮（扫完全部候选算一轮）；Remain 剩余候选数（db_score=0 的影片）。
	// 「页面显示清楚」用：让用户看到"这一批在整体里的位置"，而不是只看到 0/2000。
	Round     int   `json:"round"`
	Batch     int   `json:"batch"`
	Remain    int64 `json:"remain"`
	StartedAt int64 `json:"startedAt"`
	UpdatedAt int64 `json:"updatedAt"`
}

var (
	doubanBatchMu   sync.Mutex
	doubanBatchProg = DoubanBatchProgress{State: "idle"}
	// doubanBatchBusy 单飞：定时同步与手动补查共用一个"豆瓣外部调用批"名额
	doubanBatchBusy atomic.Bool
	// doubanBatchGen 取消句柄代际号（防旧批次清掉新批次；与 doubanBatchMu 同锁保护）
	doubanBatchGen int64
)

// DoubanBatchProgress 读进度快照。
func (s *FilmService) DoubanBatchProgress() DoubanBatchProgress {
	doubanBatchMu.Lock()
	defer doubanBatchMu.Unlock()
	return doubanBatchProg
}

func setDoubanBatchProgress(f func(p *DoubanBatchProgress)) {
	doubanBatchMu.Lock()
	defer doubanBatchMu.Unlock()
	f(&doubanBatchProg)
	doubanBatchProg.UpdatedAt = time.Now().UnixMilli()
}

// StartDoubanScoreBackfill 手动触发欠账补查（异步，立即返回）。
func (s *FilmService) StartDoubanScoreBackfill(ctx context.Context, limit int) error {
	if limit <= 0 {
		limit = doubanBackfillDefaultLimit
	}
	if limit > 20000 {
		limit = 20000
	}
	if !doubanBatchBusy.CompareAndSwap(false, true) {
		return fmt.Errorf("%w：豆瓣批次", taskcenter.ErrAlreadyRunning)
	}
	cursorMid, round := loadDoubanScanCursor(ctx)
	// 扫到头就回绕：从头开始新一轮（豆瓣后来开分的片会在新的一轮里被补上）
	if cursorMid > 0 {
		if probe, e := s.movie.ListDoubanBackfillTargets(ctx, cursorMid, 1); e == nil && len(probe) == 0 {
			cursorMid = 0
			round++
			saveDoubanScanCursor(ctx, 0, round)
			log.Printf("[douban-backfill] 已扫到末尾，回绕开始第 %d 轮", round)
		}
	}
	if round == 0 {
		round = 1
	}
	// 批次序号：回绕（cursorMid==0）时清零重新数；中途中断不影响下一次继续 +
	batch := loadDoubanScanBatch(ctx)
	if cursorMid == 0 {
		batch = 0
	}
	targets, err := s.movie.ListDoubanBackfillTargets(ctx, cursorMid, limit)
	if err != nil {
		doubanBatchBusy.Store(false)
		return err
	}
	if len(targets) == 0 {
		doubanBatchBusy.Store(false)
		return fmt.Errorf("没有需要补查的影片（有豆瓣 id 但无评分的已为 0）")
	}
	// 确认本批确实有活才占号：空批（扫尾/全部补完）不自增，避免批号虚增
	batch++
	saveDoubanScanBatch(ctx, batch)
	remainLeft, _ := s.movie.CountDoubanMissingAfter(ctx, cursorMid)
	setDoubanBatchProgress(func(p *DoubanBatchProgress) {
		*p = DoubanBatchProgress{
			State: "running", Task: "douban_backfill", Total: len(targets),
			Round: round, Batch: batch,
			StartedAt: time.Now().UnixMilli(),
			Message:   fmt.Sprintf("第%d批 · 剩余%d", batch, remainLeft),
		}
	})
	// 脱离请求 ctx（页面关掉也要跑完），但保留可取消句柄供"中途停止"
	bg, cancel := context.WithCancel(context.WithoutCancel(ctx))
	gen := setDoubanBatchCancel(cancel)
	go func() {
		defer func() { clearDoubanBatchCancel(gen); cancel() }()
		s.runDoubanBackfill(bg, targets, round, batch)
	}()
	return nil
}

func (s *FilmService) runDoubanBackfill(ctx context.Context, targets []repository.DoubanTarget, round, batch int) {
	defer doubanBatchBusy.Store(false)
	defer func() {
		if r := recover(); r != nil {
			log.Printf("[douban-backfill] panic: %v", r)
			setDoubanBatchProgress(func(p *DoubanBatchProgress) {
				p.State, p.Message = "failed", fmt.Sprintf("执行异常: %v", r)
			})
		}
	}()

	start := time.Now()
	consecutiveFail := 0 // 连续失败计数（成功/无评分即清零）
	// 断点续跑：片单总数一致才继续，否则从头（宁缺勿错）
	done := 0
	if c, ok := loadDoubanCursor(ctx, "douban_backfill"); ok && c.Total == len(targets) && c.Done < c.Total {
		done = c.Done
		// 累计计数直接恢复到进度里，UI 上 x/y 与"更新数"都接得上
		setDoubanBatchProgress(func(p *DoubanBatchProgress) {
			p.Done, p.Updated, p.NoScore, p.Failed = c.Done, c.Upd, c.NoSc, c.Failed
		})
		log.Printf("[douban-backfill] 从断点继续：%d/%d（更新 %d）", done, len(targets), c.Upd)
	}
	_ = start
	for i, t := range targets {
		if i > done && i > 0 {
			// 扫描游标按"已处理完上一部"推进：取消/熔断/panic 也能前进
			// （只在收尾推进的话，熔断后每次都会卡在同一段，永远推进不了）
			saveDoubanScanCursor(ctx, targets[i-1].Mid, round)
		}
		if i < done {
			continue // 断点之前的不重复处理
		}
		if !waitIfDoubanPaused(ctx) { // 暂停时在这里等；停止/停机则退出
			setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.State, p.Message = "failed", "已取消" })
			return
		}
		// 断点：记"已处理完 i 部"（当前这一部若中途失败/停机，下次会重做 —— 幂等）
		{
			pp := s.DoubanBatchProgress()
			saveDoubanCursor(ctx, doubanCursor{Task: "douban_backfill", Total: len(targets),
				Done: i, Upd: pp.Updated, NoSc: pp.NoScore, Failed: pp.Failed})
		}
		if ctx.Err() != nil {
			setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.State, p.Message = "failed", "已取消" })
			return
		}
		score, _, err := scoreSyncClient.SubjectRating(ctx, t.DbId)
		switch {
		case err != nil:
			consecutiveFail++
			setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.Done, p.Failed = i+1, p.Failed+1 })
			if consecutiveFail >= doubanMaxConsecutiveFail {
				log.Printf("[douban-backfill] 连续失败 %d 次，已中止（疑似被限流/风控）: 进度 %d/%d", consecutiveFail, i, len(targets))
				setDoubanBatchProgress(func(p *DoubanBatchProgress) {
					p.State = "failed"
					p.Message = fmt.Sprintf("连续失败 %d 次已中止（疑似被豆瓣限流），进度 %d/%d", consecutiveFail, i+1, len(targets))
				})
				return
			}
		case score <= 0:
			// 豆瓣确实没分：跳过，不再纠缠（这正是"半年前老片大概率没分"的那批）
			consecutiveFail = 0
			setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.Done, p.NoScore = i+1, p.NoScore+1 })
		default:
			if uerr := s.movie.UpdateDbScore(ctx, t.Mid, score); uerr != nil {
				setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.Done, p.Failed = i+1, p.Failed+1 })
				continue
			}
			consecutiveFail = 0
			setDoubanBatchProgress(func(p *DoubanBatchProgress) { p.Done, p.Updated = i+1, p.Updated+1 })
		}
		if (i+1)%50 == 0 {
			p := s.DoubanBatchProgress()
			log.Printf("[douban-backfill] 进度 %d/%d 更新=%d 无评分=%d 失败=%d", p.Done, p.Total, p.Updated, p.NoScore, p.Failed)
		}
	}
	p := s.DoubanBatchProgress()
	// 收尾文案：批次 + 剩余（按本批最后一部之后的游标算，能看到批次推进）+ 结果
	var left int64
	if len(targets) > 0 {
		left, _ = s.movie.CountDoubanMissingAfter(context.WithoutCancel(ctx), targets[len(targets)-1].Mid)
	}
	// 失败为 0 时不显示"失败 0"（用户要求：没有失败就不必出现这一项）
	msg := fmt.Sprintf("第%d批 · 剩余%d · 更新 %d，无分 %d", batch, left, p.Updated, p.NoScore)
	if p.Failed > 0 {
		msg += fmt.Sprintf("，失败 %d", p.Failed)
	}
	msg += fmt.Sprintf("（耗时 %s）", time.Since(start).Round(time.Second))
	setDoubanBatchProgress(func(x *DoubanBatchProgress) {
		x.State = "done"
		x.Message = msg
	})
	// 推进扫描游标到本批最后一部（下一批从这里往后走）
	if len(targets) > 0 {
		saveDoubanScanCursor(context.WithoutCancel(ctx), targets[len(targets)-1].Mid, p.Round)
	}
	log.Printf("[douban-backfill] %s", p.Message)
	clearDoubanCursor(context.WithoutCancel(ctx), "douban_backfill")
}
