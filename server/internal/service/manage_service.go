package service

import (
	"context"
	"crypto/md5"
	"encoding/hex"
	"errors"
	"fmt"
	"log"
	"path"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/platform/blobstore"
	"server/internal/spider"
	"server/internal/taskcenter"
	"server/internal/tmdb"
	"server/internal/versionkey"
)

// collectSourceIDRe 采集源 id 命名规则: 小写字母开头, 仅小写字母/数字/下划线, 2~32 字符。
// id 是主键且被四处以字符串引用(无外键), 规则保证跨库可读、可迁移、永不冲突保留字大小写形态。
var collectSourceIDRe = regexp.MustCompile(`^[a-z][a-z0-9_]{1,31}$`)

// siteURLRe 站点网址规则(选填): http/https 绝对 URL。
var siteURLRe = regexp.MustCompile(`^https?://\S+$`)

// sourceLabelMaxLen 采集源标签最大字数（与 collect_source.label VARCHAR(32) 对齐）。
const sourceLabelMaxLen = 32

// ManageService 后台 CRUD 编排(瘦层: 委派仓储 + 缓存失效)。
// 注: cron 实际调度注册、采集源深度校验、手动加片的多源补全 与采集引擎耦合, 留待引擎里程碑接入。
type ManageService struct {
	sources      repository.CollectSourceRepository
	crons        repository.CronTaskRepository
	siteCfg      repository.SiteConfigRepository
	versions     repository.AppVersionRepository
	files        repository.FileRepository
	category     repository.CategoryRepository
	search       repository.SearchRepository
	movie        repository.MovieRepository
	play         repository.PlaySourceRepository
	tx           repository.TxManager
	users        *UserService
	blob         blobstore.BlobStore
	health       repository.SourceHealthRepository
	speedSamples repository.SourceSpeedSampleRepository // 测速样本(P90/30天保留)
	prober       *spider.Fetcher
	tmdb         *tmdb.Client // TMDB key 保存前验真
	// OnTMDBKeyChange key 保存/清除后的回调(组合根接 backdropSvc.Kick): 新 key 立即参与下一轮回填。
	OnTMDBKeyChange func()

	// siteCollected 用的 30s 内存缓存(CountBySite 全表统计 ~800ms, 高频调用必缓存)。
	countCacheMu sync.Mutex
	countCacheAt time.Time
	countCache   map[string]int64
}

func NewManageService(
	sources repository.CollectSourceRepository, crons repository.CronTaskRepository,
	siteCfg repository.SiteConfigRepository, versions repository.AppVersionRepository,
	files repository.FileRepository, category repository.CategoryRepository,
	search repository.SearchRepository, movie repository.MovieRepository,
	play repository.PlaySourceRepository,
	health repository.SourceHealthRepository,
	speedSamples repository.SourceSpeedSampleRepository,
	tx repository.TxManager, users *UserService, blob blobstore.BlobStore,
	tmdbc *tmdb.Client,
) *ManageService {
	return &ManageService{
		sources: sources, crons: crons, siteCfg: siteCfg, versions: versions,
		files: files, category: category, search: search, movie: movie, play: play,
		health: health, speedSamples: speedSamples, tx: tx, users: users, blob: blob, tmdb: tmdbc,
		prober: spider.NewFetcherWithTimeout(probeTimeout),
	}
}

// siteCollected 各源已采集片数(30s 内存缓存)。
// CountBySite 是 movie_play_source 按 site_id 的 GROUP BY 全表统计(线上实测 ~800ms),
// 而源健康列表/健康检查会高频调用(曾观察到每 ~10s 一次), 每次都打全表会持续占用 MySQL。
// 30s 的陈旧度对"已采集片数"展示无感, 换来的 DB 压力下降是实打实的。
const siteCollectedCacheTTL = 30 * time.Second

func (s *ManageService) siteCollected(ctx context.Context) map[string]int64 {
	s.countCacheMu.Lock()
	defer s.countCacheMu.Unlock()
	if s.countCache != nil && time.Since(s.countCacheAt) < siteCollectedCacheTTL {
		return s.countCache
	}
	m, err := s.play.CountBySite(ctx)
	if err != nil {
		if s.countCache != nil {
			return s.countCache // 统计失败退回旧缓存, 展示不闪断
		}
		return nil
	}
	s.countCache, s.countCacheAt = m, time.Now()
	return m
}

// 采集源实测 / 健康度参数。
const (
	probeTimeout     = 6 * time.Second // 单次探测超时
	probeCount       = 3               // 单源探测次数(取中位/成功率)
	probeConcurrency = 6               // 全量测速并发上限

	healthFailThreshold = 3                // 连续失败达此次数 → 自动停采
	healthCheckInterval = time.Hour        // 定时健康检查间隔(代码默认 1h)
	healthInitialDelay  = 90 * time.Second // 启动后首次检查延迟(避免冷启动抖动)

	// 测速样本(2026-12-25): 每次测速存一条, 用于每源 P90 延时; 滚动保留 30 天。
	// kind: api=服务端测采集 / play=浏览器端测播放 / app=安卓播放器源测速
	speedSampleRetention = 30 * 24 * time.Hour
	SpeedKindAPI         = "api"
	SpeedKindPlay        = "play"
	SpeedKindApp         = "app"
)

// UploadImage 保存上传图片到 BlobStore + files 元数据, 返回记录。
func (s *ManageService) UploadImage(ctx context.Context, fileName string, data []byte, relevanceId int64) (*entity.FileInfo, error) {
	ext := strings.ToLower(path.Ext(fileName))
	if ext == "" {
		ext = ".jpg"
	}
	key := "gallery/" + strconv.FormatInt(time.Now().UnixNano(), 10) + ext
	url, err := s.blob.Save(ctx, key, data)
	if err != nil {
		return nil, err
	}
	f := &entity.FileInfo{Link: url, ObjectKey: key, RelevanceId: relevanceId, Type: entity.FileTypeCover, FileType: strings.TrimPrefix(ext, ".")}
	if err := s.files.Create(ctx, f); err != nil {
		return nil, err
	}
	return f, nil
}

// UploadApk 保存上传 APK 到 BlobStore, 返回访问 URL(文件名经 blobstore 白名单校验防穿越)。
// UploadApk 接收安装包并落到 `apk/<文件名>`。
//
// <p>**必须校验内容与后缀**（2026-12-15 审查发现）：落盘目录由 nginx 以 `/filestore/` 静态直服，
// 任意文件都能传的话，一个 `.html` 就能在同域被浏览器当网页渲染（存储型 XSS：可以读 cookie
// 里的 token），`.svg` 同理。这里两道闸：
// <ol>
//
//	<li>后缀只认 `.apk`（大小写不敏感）；</li>
//	<li>内容必须是 zip 容器（APK 是 zip），校验前 4 字节 `PK` —— 只查后缀挡不住
//	    "把 .html 改名成 .apk"。</li>
//
// </ol>
func (s *ManageService) UploadApk(ctx context.Context, fileName string, data []byte) (url string, md5Sum string, err error) {
	base := path.Base(strings.ReplaceAll(fileName, "\\", "/"))
	if !strings.HasSuffix(strings.ToLower(base), ".apk") {
		return "", "", fmt.Errorf("%w: 只接受 .apk 安装包", domain.ErrInvalidArgument)
	}
	if len(data) < 4 || data[0] != 0x50 || data[1] != 0x4b ||
		!(data[2] == 0x03 && data[3] == 0x04 || data[2] == 0x05 && data[3] == 0x06) {
		return "", "", fmt.Errorf("%w: 文件内容不是 zip/apk", domain.ErrInvalidArgument)
	}
	url, err = s.blob.Save(ctx, "apk/"+base, data)
	if err != nil {
		return "", "", err
	}
	// md5（2026-12-29）：从本次上传的字节现算，给管理端随建版本记录一起提交（存 app_version.md5）；
	// 安卓端「复用已下载的缓存包」前拿它校验字节一致（对不上就重新下载）。
	return url, md5HexBytes(data), nil
}

// md5HexBytes 字节的 MD5，小写十六进制（与安卓侧 MessageDigest("MD5") 输出一致）。
func md5HexBytes(b []byte) string {
	sum := md5.Sum(b)
	return hex.EncodeToString(sum[:])
}

// isMD5Hex 是否 32 位小写十六进制 MD5。
func isMD5Hex(s string) bool {
	if len(s) != 32 {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if (c < '0' || c > '9') && (c < 'a' || c > 'f') {
			return false
		}
	}
	return true
}

// DashboardData 仪表盘统计。
type DashboardData struct {
	FilmCount    int64 `json:"filmCount"`
	CollectCount int64 `json:"collectCount"` // 当前启用采集源数
	CronCount    int64 `json:"cronCount"`
	TodayNew     int64 `json:"todayNew"`     // 今日新增影片(按 created_at)
	WeekNew      int64 `json:"weekNew"`      // 近 7 天新增影片
	PendingFails int64 `json:"pendingFails"` // 待补采的失败页数(由 handler 从采集服务注入)
}

// Dashboard 仪表盘统计。任一查询失败必须显式返回错误 —— 此前五处 `err == nil` 静默吞错,
// DB 异常时影片总数/今日新增等全部显示为假的 0, 前端无从区分"真的是 0"与"查询失败"
// (2026-11-03 管理端复核修复; handler 据此返回失败, 前端走既有错误态提示重试)。
func (s *ManageService) Dashboard(ctx context.Context) (DashboardData, error) {
	d := DashboardData{}
	_, total, err := s.search.Filter(ctx, repository.FilterSpec{}, repository.Page{Current: 1, Size: 1})
	if err != nil {
		return d, err
	}
	d.FilmCount = total
	srcs, err := s.sources.List(ctx, true) // 仅启用源
	if err != nil {
		return d, err
	}
	d.CollectCount = int64(len(srcs))
	crons, err := s.crons.List(ctx)
	if err != nil {
		return d, err
	}
	d.CronCount = int64(len(crons))
	// 今日/近一周新增 (created_at 毫秒; 用服务端本地时区, 部署为北京时间)
	now := time.Now()
	startOfToday := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())
	if d.TodayNew, err = s.search.CountCreatedSince(ctx, startOfToday.UnixMilli()); err != nil {
		return d, err
	}
	if d.WeekNew, err = s.search.CountCreatedSince(ctx, now.AddDate(0, 0, -7).UnixMilli()); err != nil {
		return d, err
	}
	return d, nil
}

// DailyNewFilms 近 days 天按自然日分桶的影片新增数（created_at 毫秒，服务端本地时区，缺日补 0）。
func (s *ManageService) DailyNewFilms(ctx context.Context, days int) ([]repository.DayCount, error) {
	days = clampTrendDays(days)
	now := time.Now()
	start := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location()).AddDate(0, 0, -(days - 1))
	pts, err := s.search.CountCreatedByDay(ctx, start.UnixMilli())
	if err != nil {
		return nil, err
	}
	return fillDayCounts(pts, days), nil
}

// ---- 站点配置 ----

func (s *ManageService) GetSite(ctx context.Context) (*entity.SiteConfig, error) {
	return s.siteCfg.Get(ctx)
}

// ---- 运行参数(后台「系统设置」: 账号与安全 / 采集性能) ----

// 默认值(与 migration 000028 的列默认一致)。DB 为 0 时按此兜底。
const (
	DefaultAuthTokenTTLHours  = 168 // 7 天
	DefaultMaxDeviceLogin     = 5
	DefaultSpiderMaxGoroutine = 32
	// 采集并发硬上限(2026-10-21 由代码常量搬进后台): 主站每页写三表, 过高会批量死锁;
	// 从站只写播放源行, 但高并发会触发源站限流(实测 403)。
	DefaultSpiderMasterWorkers = 12
	DefaultSpiderSlaveWorkers  = 8
)

// RuntimeSettings 运行参数视图(全部是"下次才生效"的项, 后台需在文案里讲清)。
type RuntimeSettings struct {
	AuthTokenTTLHours int `json:"authTokenTtlHours"` // 只影响新签发 token
	MaxDeviceLogin    int `json:"maxDeviceLogin"`    // 下次登录时按新值裁最旧设备
	// SpiderMaxGoroutine 采集并发总上限: 实际并发 = min(本值, 主站/从站硬上限, 页数)。
	SpiderMaxGoroutine     int `json:"spiderMaxGoroutine"`
	SpiderMasterMaxWorkers int `json:"spiderMasterMaxWorkers"` // 主站硬上限(默认 12)
	SpiderSlaveMaxWorkers  int `json:"spiderSlaveMaxWorkers"`  // 从站硬上限(默认 8)
}

// RuntimeSettings 读当前运行参数(缺省/非法值回退默认)。
func (s *ManageService) RuntimeSettings(ctx context.Context) (RuntimeSettings, error) {
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return RuntimeSettings{}, err
	}
	out := RuntimeSettings{
		AuthTokenTTLHours:      c.AuthTokenTTLHours,
		MaxDeviceLogin:         c.MaxDeviceLogin,
		SpiderMaxGoroutine:     c.SpiderMaxGoroutine,
		SpiderMasterMaxWorkers: c.SpiderMasterMaxWorkers,
		SpiderSlaveMaxWorkers:  c.SpiderSlaveMaxWorkers,
	}
	if out.AuthTokenTTLHours <= 0 {
		out.AuthTokenTTLHours = DefaultAuthTokenTTLHours
	}
	if out.MaxDeviceLogin <= 0 {
		out.MaxDeviceLogin = DefaultMaxDeviceLogin
	}
	if out.SpiderMaxGoroutine <= 0 {
		out.SpiderMaxGoroutine = DefaultSpiderMaxGoroutine
	}
	if out.SpiderMasterMaxWorkers <= 0 {
		out.SpiderMasterMaxWorkers = DefaultSpiderMasterWorkers
	}
	if out.SpiderSlaveMaxWorkers <= 0 {
		out.SpiderSlaveMaxWorkers = DefaultSpiderSlaveWorkers
	}
	return out, nil
}

// SaveRuntimeSettings 写运行参数。范围校验防手滑
// (登录 1h~1 年、设备 1~50、采集并发与主站/从站硬上限 1~256)。
// 三者不强制大小关系: 实际并发取 min, 配小了不会出错, 只是白配。
func (s *ManageService) SaveRuntimeSettings(ctx context.Context, in RuntimeSettings) error {
	if in.AuthTokenTTLHours < 1 || in.AuthTokenTTLHours > 8760 ||
		in.MaxDeviceLogin < 1 || in.MaxDeviceLogin > 50 ||
		in.SpiderMaxGoroutine < 1 || in.SpiderMaxGoroutine > 256 ||
		in.SpiderMasterMaxWorkers < 1 || in.SpiderMasterMaxWorkers > 256 ||
		in.SpiderSlaveMaxWorkers < 1 || in.SpiderSlaveMaxWorkers > 256 {
		return domain.ErrInvalidArgument
	}
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	c.AuthTokenTTLHours = in.AuthTokenTTLHours
	c.MaxDeviceLogin = in.MaxDeviceLogin
	c.SpiderMaxGoroutine = in.SpiderMaxGoroutine
	c.SpiderMasterMaxWorkers = in.SpiderMasterMaxWorkers
	c.SpiderSlaveMaxWorkers = in.SpiderSlaveMaxWorkers
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// normalizeShellDefault 归一化壳默认策略：空串按 auto（历史行都是空串），
// 只接受 auto|web|native；其余一律拒绝（不静默兜底成 auto，否则写错值永远发现不了）。
func normalizeShellDefault(v string) (string, bool) {
	switch v {
	case "":
		return "auto", true
	case "auto", "web", "native":
		return v, true
	default:
		return "", false
	}
}

func (s *ManageService) SaveSite(ctx context.Context, c *entity.SiteConfig) error {
	// 本入口只写「站点信息」表单的字段; 其余列在实体上是 json:"-"(管理端绑不进来, 恒为零值),
	// 而落库是 UpdateAll upsert ⇒ 必须逐列回填库内现值, 否则保存站点信息会把它们清零。
	// 独立维护的列: TMDB 凭据、邮件与注册(register_mode + smtp_* + 日配额)、运行参数(登录策略/采集并发)。
	// 站名必填: 前端标了红星, 但绑定实体无 binding 规则, 这里兜底防空站名落库。
	if strings.TrimSpace(c.SiteName) == "" {
		return domain.ErrInvalidArgument
	}
	// 读不到现值就**不能继续**（fail-closed）：本入口是 UpdateAll upsert，
	// 回填依赖"先读后写"。Get 失败时若照旧落库，TMDB 凭据、SMTP 密码、注册模式、
	// 采集并发、直播开关、壳灰度策略这些不由本表单维护的列会被一次零值覆盖，
	// 且没有任何提示。宁可不保存，也不静默毁掉它们。
	cur, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	// 站点级「后台默认主题」(000082): 缺省（空串 —— 没刷新的旧前端 / PWA 缓存的老 JS 不带该字段）
	// = 沿用库内现值（同其它列的「回填现值」约定，不能把已配好的 light 冲回 dark）；
	// 非空时只认 dark / light，其余一律回退 dark（防止任意串落库）。
	switch c.AdminDefaultTheme {
	case "":
		c.AdminDefaultTheme = cur.AdminDefaultTheme
		if c.AdminDefaultTheme != "light" {
			c.AdminDefaultTheme = "dark"
		}
	case "dark", "light":
	default:
		c.AdminDefaultTheme = "dark"
	}
	c.TmdbAPIKey = cur.TmdbAPIKey
	c.RegisterMode = cur.RegisterMode
	c.SmtpEnabled = cur.SmtpEnabled
	c.SmtpHost = cur.SmtpHost
	c.SmtpPort = cur.SmtpPort
	c.SmtpSecure = cur.SmtpSecure
	c.SmtpUser = cur.SmtpUser
	c.SmtpPass = cur.SmtpPass
	c.SmtpFromName = cur.SmtpFromName
	c.MailDailyQuota = cur.MailDailyQuota
	c.AuthTokenTTLHours = cur.AuthTokenTTLHours
	c.MaxDeviceLogin = cur.MaxDeviceLogin
	c.SpiderMaxGoroutine = cur.SpiderMaxGoroutine
	c.SpiderMasterMaxWorkers = cur.SpiderMasterMaxWorkers
	c.SpiderSlaveMaxWorkers = cur.SpiderSlaveMaxWorkers
	c.DanmuEnabled = cur.DanmuEnabled
	// live_nav_enabled 不在「站点信息」表单里(updateBasic 是显式字段列表), 走独立
	// /manage/live-nav 端点维护; 这里回填防 UpdateAll 清零。
	c.LiveNavEnabled = cur.LiveNavEnabled
	// shell_default / shell_native_percent 同样不在「站点信息」表单里，必须回填，
	// 否则改一次站名就把灰度策略清零（回落到 100% auto）。
	c.ShellDefault = cur.ShellDefault
	c.ShellNativePercent = cur.ShellNativePercent
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// ---- 直播顶栏入口开关（独立小端点: 一个布尔不值得进「站点信息」表单字段列表）----

// GetLiveNav 读直播顶栏开关(000038 live_nav_enabled, 0 值兜底为开=迁移前行为)。
func (s *ManageService) GetLiveNav(ctx context.Context) (bool, error) {
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return false, err
	}
	return c.LiveNavEnabled != 0, nil
}

// SaveLiveNav 写直播顶栏开关并失效配置缓存(公开 /config/site 下次回源即带新值)。
func (s *ManageService) SaveLiveNav(ctx context.Context, enabled bool) error {
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	if enabled {
		c.LiveNavEnabled = 1
	} else {
		c.LiveNavEnabled = 0
	}
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// ---- 弹幕服务后台配置（独立 DTO 端点，仿 MailConfig 范式：site_config 两列 json:"-" 硬隔离）----

// DanmuConfigView GET /manage/danmu-config: 弹幕总开关（聚合弹幕按标题匹配, 不开放平台维度）。
type DanmuConfigView struct {
	Enabled int `json:"enabled"` // 0 关(默认) / 1 开
}

// DanmuConfigInput PUT /manage/danmu-config: enabled 0/1。
type DanmuConfigInput struct {
	Enabled int `json:"enabled"`
}

// GetDanmuConfig 读弹幕后台配置。
func (s *ManageService) GetDanmuConfig(ctx context.Context) (DanmuConfigView, error) {
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return DanmuConfigView{}, err
	}
	return DanmuConfigView{Enabled: c.DanmuEnabled}, nil
}

// SaveDanmuConfig 写弹幕后台配置: enabled 仅 0/1。
// 保存后失效配置缓存; 弹幕服务按进程内 30s 配置快照生效（最长 30s 延迟, 见 danmu_service.go
// danmuCfgSnapshot —— 如需立即生效可在保存路径加快照失效钩子）。
func (s *ManageService) SaveDanmuConfig(ctx context.Context, in DanmuConfigInput) error {
	if in.Enabled != 0 && in.Enabled != 1 {
		return domain.ErrInvalidArgument
	}
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	c.DanmuEnabled = in.Enabled
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// SetTMDBKey 保存 TMDB 凭据(v3 key / v4 token): 保存前到 TMDB 验真, 存错 key 会让横图静默不回填。
// 成功后失效配置缓存并触发回调(横图 worker 下一轮立即用新 key)。
func (s *ManageService) SetTMDBKey(ctx context.Context, key string) error {
	key = strings.TrimSpace(key)
	if key == "" {
		return domain.ErrInvalidArgument
	}
	if err := s.tmdb.Verify(ctx, key); err != nil {
		return err
	}
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	changed := c.TmdbAPIKey != key
	c.TmdbAPIKey = key
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	if changed {
		safeNotify("tmdb key change", s.OnTMDBKeyChange)
	}
	return nil
}

// ClearTMDBKey 清除凭据: 下一轮横图 worker 探测到空 key 即整体停摆(本地已回填的图片不受影响)。
func (s *ManageService) ClearTMDBKey(ctx context.Context) error {
	c, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	if c.TmdbAPIKey == "" {
		return nil
	}
	c.TmdbAPIKey = ""
	if err := s.siteCfg.Save(ctx, c); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// ---- 采集源 ----

func (s *ManageService) ListSources(ctx context.Context) ([]entity.CollectSource, error) {
	return s.sources.List(ctx, false)
}

func (s *ManageService) GetSource(ctx context.Context, id string) (*entity.CollectSource, error) {
	return s.sources.Get(ctx, id)
}

// UpsertSource 新增/编辑采集源(站点网址 siteUrl 可选, 填了须为 http/https; 由 handler 绑定 JSON → repo Upsert 全列写入)。
// id 必须符合 collectSourceIDRe —— 落库后不可改(改 id 等于新建, 播放源/失败台账/健康表的字符串引用全部悬挂)。
func (s *ManageService) UpsertSource(ctx context.Context, src *entity.CollectSource) error {
	if !collectSourceIDRe.MatchString(src.Id) {
		return domain.ErrInvalidSourceID
	}
	if src.SiteUrl != "" && !siteURLRe.MatchString(src.SiteUrl) {
		return domain.ErrInvalidSourceID // 站点网址选填, 填了必须是 http(s):// URL
	}
	// 标签（2026-12-29）: 列宽 VARCHAR(32), 超长直接拒（否则 MySQL 严格模式报 1406 变成 500）
	src.Label = strings.TrimSpace(src.Label)
	if runeLen(src.Label) > sourceLabelMaxLen {
		return domain.ErrSourceLabelTooLong
	}
	dup, err := s.sources.ExistsByUri(ctx, src.Uri, src.Id)
	if err != nil {
		return err
	}
	if dup {
		return domain.ErrSourceUriTaken // 文案直达管理页, 不用裸 ErrConflict
	}
	if err := s.sources.Upsert(ctx, src); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

func (s *ManageService) DeleteSource(ctx context.Context, id string) error {
	src, err := s.sources.Get(ctx, id)
	if err != nil {
		return err
	}
	if src.Grade == entity.GradeMaster {
		return domain.ErrMasterUndeletable // 文案直达管理页, 不用裸 ErrConflict
	}
	if err := s.sources.Delete(ctx, id); err != nil {
		return err
	}
	cache.InvalidateConfig(ctx)
	return nil
}

// CollectTestResult 采集源实测结果(多次探测取统计)。
type CollectTestResult struct {
	Ok            bool   `json:"ok"`                   // 至少一次成功并解析到影片
	Probes        int    `json:"probes"`               // 探测次数
	OkCount       int    `json:"okCount"`              // 成功次数
	LatencyMs     int64  `json:"latencyMs"`            // 成功探测的中位延时(采集 API)
	BestMs        int64  `json:"bestMs"`               // 最快一次延时
	Films         int    `json:"films"`                // 首页解析到的影片数(0 可疑)
	PageCount     int    `json:"pageCount"`            // 分页总数
	Total         int    `json:"total"`                // 目录总片数(资源最全判定)
	PlayLatencyMs int64  `json:"playLatencyMs"`        // 服务端抽样 m3u8 延时(0=未测), 供播放线路排序
	SampleM3u8    string `json:"sampleM3u8,omitempty"` // 探测解析到的样本 m3u8(端侧播放测速用)
	Message       string `json:"message"`
}

// SourceTestResult 批量测速结果(带站点标识, 便于前端排序)。
type SourceTestResult struct {
	Id   string `json:"id"`
	Name string `json:"name"`
	CollectTestResult
}

// TestSource 对单源连续打真实采集请求(ac=detail), 实测延时/成功率/可采集性, 并写入健康度。
// 顺带抽样服务端拉取样本 m3u8 的延时(供播放线路排序)。
func (s *ManageService) TestSource(ctx context.Context, id string) (CollectTestResult, error) {
	src, err := s.sources.Get(ctx, id)
	if err != nil {
		return CollectTestResult{}, err
	}
	res := s.probeSource(ctx, src)
	s.recordHealth(ctx, src.Id, res)
	return res, nil
}

// TestAllSources 并发测速全部采集源(含停用, 便于启用前评估), 并写入健康度。
func (s *ManageService) TestAllSources(ctx context.Context) ([]SourceTestResult, error) {
	srcs, err := s.sources.List(ctx, false)
	if err != nil {
		return nil, err
	}
	out := make([]SourceTestResult, len(srcs))
	sem := make(chan struct{}, probeConcurrency)
	var wg sync.WaitGroup
	for i := range srcs {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			src := srcs[i]
			res := s.probeSource(ctx, &src)
			s.recordHealth(ctx, src.Id, res)
			out[i] = SourceTestResult{Id: src.Id, Name: src.Name, CollectTestResult: res}
		}(i)
	}
	wg.Wait()
	return out, nil
}

// probeSource 连续探测 probeCount 次后汇总(prober 复用 safehttp 客户端, 并发安全),
// 并量目录大小 + 抽样一条 m3u8 的播放延时。
func (s *ManageService) probeSource(ctx context.Context, src *entity.CollectSource) CollectTestResult {
	lats := make([]int64, 0, probeCount)
	films, pageCount, total := 0, 0, 0
	sampleM3u8 := ""
	var lastErr error
	for i := 0; i < probeCount; i++ {
		pr, err := s.prober.Probe(ctx, src)
		if err != nil {
			lastErr = err
			continue
		}
		lats = append(lats, pr.LatencyMs)
		if pr.Films > films {
			films = pr.Films
		}
		if pr.PageCount > pageCount {
			pageCount = pr.PageCount
		}
		if pr.Total > total {
			total = pr.Total
		}
		if sampleM3u8 == "" && pr.SampleM3u8 != "" {
			sampleM3u8 = pr.SampleM3u8
		}
	}
	res := summarizeProbes(probeCount, lats, films, lastErr)
	res.PageCount = pageCount
	if total == 0 && pageCount > 0 && films > 0 {
		total = pageCount * films // total 缺省时按 分页数×首页片数 估算目录大小
	}
	res.Total = total
	// 服务端抽样 m3u8: 计时拉取一次, 延时供播放线路排序。该指标与"采集速度"同源产出, 随测采集一起刷新。
	if sampleM3u8 != "" {
		res.SampleM3u8 = sampleM3u8
		if pl, err := s.prober.MeasureURL(ctx, sampleM3u8); err == nil {
			res.PlayLatencyMs = pl
		}
	}
	return res
}

// summarizeProbes 纯函数: 把多次探测的延时/影片数/末次错误汇总成实测结果(便于单测)。
func summarizeProbes(probes int, lats []int64, films int, lastErr error) CollectTestResult {
	r := CollectTestResult{Probes: probes, OkCount: len(lats), Films: films}
	if len(lats) == 0 {
		r.Message = "全部探测失败"
		if lastErr != nil {
			r.Message = lastErr.Error()
		}
		return r
	}
	sorted := append([]int64(nil), lats...)
	sort.Slice(sorted, func(i, j int) bool { return sorted[i] < sorted[j] })
	r.BestMs = sorted[0]
	r.LatencyMs = sorted[len(sorted)/2] // 中位
	r.Ok = films > 0
	switch {
	case films == 0:
		r.Message = "连通但首页未解析到影片(格式不符或需鉴权)"
	case r.OkCount < probes:
		r.Message = fmt.Sprintf("可用但不稳定 (%d/%d 成功)", r.OkCount, probes)
	default:
		r.Message = "连通正常"
	}
	return r
}

// ---- 健康度 / 自动停采 ----

// SourceHealthView 健康度面板单条(采集源元信息 + 健康快照)。
type SourceHealthView struct {
	Id               string `json:"id"`
	Name             string `json:"name"`
	State            bool   `json:"state"` // 管理员启用开关(与 suppressed 正交)
	Grade            int8   `json:"grade"`
	IsMaster         bool   `json:"isMaster"` // 当前主站(grade=0)
	Status           string `json:"status"`
	Suppressed       bool   `json:"suppressed"`
	LatencyMs        int64  `json:"latencyMs"`
	Films            int    `json:"films"`
	PageCount        int    `json:"pageCount"`
	Collected        int64  `json:"collected"`     // 已采集片数(movie_play_source 该源行数, 实时)
	Total            int    `json:"total"`         // 目录总片数(资源最全)
	PlayLatencyMs    int64  `json:"playLatencyMs"` // 服务端抽样 m3u8 延时(0=未测, 播放线路排序用)
	OkCount          int    `json:"okCount"`
	Probes           int    `json:"probes"`
	ConsecutiveFails int    `json:"consecutiveFails"`
	Message          string `json:"message"`
	CheckedAt        int64  `json:"checkedAt"`
	// 测速拆分: 采集=服务端 API, 播放=浏览器端直连 CDN(回传落库)。
	ApiCheckedAt   int64  `json:"apiCheckedAt"`
	PlayLatencyWeb int64  `json:"playLatencyWeb"`
	PlayCheckedAt  int64  `json:"playCheckedAt"`
	SampleM3u8     string `json:"sampleM3u8"` // 样本 m3u8(端侧播放测速用)
	// 测速样本 P90(2026-12-25; 口径 2026-12-28 起 = 每 5 秒内容下载耗时 ms): 近 30 天「播放侧(app/play)成功」样本的 P90 与样本数(0=无样本)。
	P90Ms      int64 `json:"p90Ms"`
	P90Samples int   `json:"p90Samples"`
	// DominantResolution 主要分辨率(2026-12-25): app 测速样本里出现最多的分辨率(如 1920x1080); 空=无样本。
	DominantResolution string `json:"dominantResolution"`
	// Tier 采集源质量档位(2026-12-25): preferred 优选 / normal 普通 / poor 较差 / unknown 未评。
	Tier string `json:"tier"`
}

// ---- 采集源质量档位（2026-12-25；阈值 2026-12-29 随测速口径重标定）----
//
// 依据近 30 天「播放侧」测速样本的 P90 + 主要分辨率给采集源分档。
//
// 口径（2026-12-28 起 web/安卓同尺）：样本值 = 「每 5 秒内容需要多少 ms 下载完」，
// 5000ms = 追不上实时播放的临界（5 秒的内容要 5 秒才下完）；越小余量越大。
//
//	preferred 优选：样本充足 且 P90 <= 2500ms（≥2 倍余量）且 主分辨率 >= 720p
//	poor      较差：P90 > 5000ms（追不上实时，必卡）或 主分辨率 < 480p
//	normal    普通：其余（含分辨率未知）
//	unknown   未评：播放侧成功样本 < 5（样本极少时 P90 等于最大值，不足以代表常态）
//
// 消费方：「自动切源只在优选源」「优选源永远显示在前面」(web/安卓统一读 sources[].tier)。
const (
	SourceTierPreferred = "preferred"
	SourceTierNormal    = "normal"
	SourceTierPoor      = "poor"
	SourceTierUnknown   = "unknown"

	sourceTierMinSamples      = 5
	sourceTierPreferredP90Ms  = 2500 // 每 5 秒内容下载耗时 ≤2500ms = ≥2 倍余量
	sourceTierPreferredHeight = 720
	sourceTierPoorP90Ms       = 5000 // >5000ms = 追不上实时播放（5 秒内容要 >5 秒下完）
	sourceTierPoorHeight      = 480
)

// sourceTierOf 纯函数：按播放侧 P90 延时 + 样本数 + 主分辨率算档位（便于单测）。
func sourceTierOf(p90Ms int64, samples int, resolution string) string {
	if samples < sourceTierMinSamples || p90Ms <= 0 {
		return SourceTierUnknown
	}
	h := resolutionHeight(resolution)
	if (h > 0 && h < sourceTierPoorHeight) || p90Ms > sourceTierPoorP90Ms {
		return SourceTierPoor
	}
	if p90Ms <= sourceTierPreferredP90Ms && h >= sourceTierPreferredHeight {
		return SourceTierPreferred
	}
	return SourceTierNormal
}

// resolutionHeight 「宽x高」字符串的像素高（如 1920x1080 → 1080）；解析不了返回 0。
func resolutionHeight(res string) int {
	i := strings.IndexByte(res, 'x')
	if i <= 0 || i >= len(res)-1 {
		return 0
	}
	h, err := strconv.Atoi(res[i+1:])
	if err != nil || h <= 0 {
		return 0
	}
	return h
}

// sourceSpeedSummary 近 30 天播放侧测速样本的三张表（P90 / 样本数 / 主要分辨率）。
type sourceSpeedSummary struct {
	p90     map[string]int64
	samples map[string]int
	domRes  map[string]string
}

// speedSummary 查近 30 天播放侧样本摘要；仓储缺失/查询失败 → 空表（不阻断调用方）。
func (s *ManageService) speedSummary(ctx context.Context) sourceSpeedSummary {
	out := sourceSpeedSummary{p90: map[string]int64{}, samples: map[string]int{}, domRes: map[string]string{}}
	if s.speedSamples == nil {
		return out
	}
	since := time.Now().Add(-speedSampleRetention).UnixMilli()
	if rows, e := s.speedSamples.P90Since(ctx, since); e == nil {
		for _, row := range rows {
			if row.SourceId == "" {
				continue
			}
			out.p90[row.SourceId] = row.P90Ms
			out.samples[row.SourceId] = row.Samples
		}
	} else {
		log.Printf("speed p90 query: %v", e)
	}
	if rows, e := s.speedSamples.DominantResolutionSince(ctx, since); e == nil {
		for _, row := range rows {
			if row.SourceId != "" && row.Resolution != "" {
				out.domRes[row.SourceId] = row.Resolution
			}
		}
	} else {
		log.Printf("speed resolution query: %v", e)
	}
	return out
}

// SourceMeta 单源画像（2026-12-25 质量档位 + 2026-12-29 标签）：公开接口 sources[] 用。
type SourceMeta struct {
	Tier       string
	Resolution string
	// Label 采集源标签（如「高清」「播放快/高清」）: 后台采集源页维护, 端侧要展示时直接用。
	Label string
}

// SourceMetaMap 采集源 id → 画像（标签 + 近 30 天播放侧样本的 tier / 主分辨率）。
// 供公开接口给每部片子的 sources[] 挂 label / tier / resolution（web/安卓统一消费）。
// 标签来自 collect_source（没样本也有）; tier / 分辨率只有近 30 天有播放侧样本的源才有。
func (s *ManageService) SourceMetaMap(ctx context.Context) map[string]SourceMeta {
	sum := s.speedSummary(ctx)
	out := make(map[string]SourceMeta, len(sum.p90))
	if s.sources != nil {
		if srcs, err := s.sources.List(ctx, false); err == nil {
			for _, src := range srcs {
				if src.Label != "" {
					out[src.Id] = SourceMeta{Label: src.Label}
				}
			}
		}
	}
	for id, p90 := range sum.p90 {
		m := out[id]
		m.Tier = sourceTierOf(p90, sum.samples[id], sum.domRes[id])
		m.Resolution = sum.domRes[id]
		out[id] = m
	}
	return out
}

// ListHealth 健康度面板: 全部采集源左连健康快照(无快照 → unknown)。
func (s *ManageService) ListHealth(ctx context.Context) ([]SourceHealthView, error) {
	srcs, err := s.sources.List(ctx, false)
	if err != nil {
		return nil, err
	}
	hm := map[string]entity.SourceHealth{}
	if s.health != nil {
		if hs, e := s.health.List(ctx); e == nil {
			for _, h := range hs {
				hm[h.SourceId] = h
			}
		}
	}
	// 已采集片数: GROUP BY site_id 全量统计(实测 ~800ms), 30s 内存缓存兜住高频调用。
	var collected map[string]int64
	if s.play != nil {
		collected = s.siteCollected(ctx)
	}
	// 测速样本摘要(2026-12-25): 播放侧 P90 + 样本数 + 主要分辨率(仓储缺失/失败 → 空 map, 不阻断健康度)。
	sp := s.speedSummary(ctx)
	p90s, p90cnt, domRes := sp.p90, sp.samples, sp.domRes
	out := make([]SourceHealthView, 0, len(srcs))
	for _, src := range srcs {
		v := SourceHealthView{
			Id: src.Id, Name: src.Name, State: src.State == entity.StateEnabled,
			Grade: src.Grade, IsMaster: src.Grade == entity.GradeMaster, Status: entity.HealthUnknown,
			Collected: collected[src.Id], P90Ms: p90s[src.Id], P90Samples: p90cnt[src.Id],
			DominantResolution: domRes[src.Id],
			Tier:               sourceTierOf(p90s[src.Id], p90cnt[src.Id], domRes[src.Id]),
		}
		if h, ok := hm[src.Id]; ok {
			if h.Status != "" {
				v.Status = h.Status
			}
			v.Suppressed = h.Suppressed
			v.LatencyMs = h.LatencyMs
			v.Films = h.Films
			v.PageCount = h.PageCount
			v.Total = h.Total
			v.PlayLatencyMs = h.PlayLatencyMs
			v.OkCount = h.OkCount
			v.Probes = h.Probes
			v.ConsecutiveFails = h.ConsecutiveFails
			v.Message = h.Message
			v.CheckedAt = h.CheckedAt
			v.ApiCheckedAt = h.ApiCheckedAt
			v.PlayLatencyWeb = h.PlayLatencyWeb
			v.PlayCheckedAt = h.PlayCheckedAt
			v.SampleM3u8 = h.SampleM3u8
		}
		out = append(out, v)
	}
	return out, nil
}

// recordHealth 把一次探测结果合并进健康度并持久化(健康设施故障只记日志, 不影响测速)。
func (s *ManageService) recordHealth(ctx context.Context, id string, res CollectTestResult) {
	now := time.Now().UnixMilli()
	if s.health == nil {
		return
	}
	prev, _ := s.health.Get(ctx, id) // 未命中 prev=nil
	h := applyHealth(prev, res, healthFailThreshold, now)
	h.SourceId = id
	if err := s.health.Upsert(ctx, h); err != nil {
		log.Printf("recordHealth %s: %v", id, err)
	}
	// 每次测采集也存一条样本(2026-12-25): 供 P90 延时统计(30 天滚动)。
	s.appendSpeedSamples(ctx, []entity.SourceSpeedSample{{
		SourceId: id, Kind: SpeedKindAPI, Ok: res.Ok, LatencyMs: res.LatencyMs, CreatedAt: now,
	}})
}

// appendSpeedSamples 写入测速样本(失败只记日志, 不影响主流程)。
func (s *ManageService) appendSpeedSamples(ctx context.Context, samples []entity.SourceSpeedSample) {
	if s.speedSamples == nil || len(samples) == 0 {
		return
	}
	if err := s.speedSamples.Insert(ctx, samples); err != nil {
		log.Printf("recordSpeedSamples: %v", err)
	}
}

// PlayerSpeedItem 安卓播放器一次测速的单个源结果(上报口径)。
type PlayerSpeedItem struct {
	SourceId  string `json:"sourceId"`
	Ok        bool   `json:"ok"`
	ElapsedMs int64  `json:"elapsedMs"`
	// Resolution 探测到的分辨率（m3u8 master 的 RESOLUTION，如 1920x1080）；无/非法 → 空串。
	Resolution string `json:"resolution"`
}

// resolutionRe 合法的「宽x高」分辨率串（如 1920x1080）；不合法的记空串（宁缺勿错）。
var resolutionRe = regexp.MustCompile(`^[0-9]{2,5}x[0-9]{2,5}$`)

// canonicalCollectSourceId 把客户端源 id 归一成采集源 id(测速样本按采集源聚合):
// 安卓 sources[].id 是「采集源id:playFrom」复合键（如 src_lz:lzm3u8）→ 取 ':' 前段;
// 已经是裸采集源 id 的原样返回。
func canonicalCollectSourceId(id string) string {
	if i := strings.IndexByte(id, ':'); i > 0 {
		return id[:i]
	}
	return id
}

// RecordPlayerSpeeds 存安卓播放器一轮源测速的结果(每次测速一批, 每源一条样本)。
// 只收已知采集源的 source_id(源表不存在的 tid 直接丢弃, 不让脏 id 堆进样本表)。
func (s *ManageService) RecordPlayerSpeeds(ctx context.Context, items []PlayerSpeedItem) error {
	if s.speedSamples == nil || len(items) == 0 {
		return nil
	}
	srcs, err := s.sources.List(ctx, false)
	if err != nil {
		return err
	}
	known := make(map[string]struct{}, len(srcs))
	for _, src := range srcs {
		known[src.Id] = struct{}{}
	}
	now := time.Now().UnixMilli()
	out := make([]entity.SourceSpeedSample, 0, len(items))
	for _, it := range items {
		// 安卓侧源 id 是复合键「采集源id:playFrom」（如 src_lz:lzm3u8）→ 归一成采集源 id 再落样本；
		// 否则 known 查不到会整批静默丢弃（2026-12-25 审查发现的口径 bug：之前按裸 id 直接比）。
		sid := canonicalCollectSourceId(it.SourceId)
		if sid == "" || it.ElapsedMs < 0 || it.ElapsedMs > 600_000 {
			continue
		}
		if _, ok := known[sid]; !ok {
			continue
		}
		res := ""
		if resolutionRe.MatchString(it.Resolution) {
			res = it.Resolution
		}
		out = append(out, entity.SourceSpeedSample{
			SourceId: sid, Kind: SpeedKindApp, Ok: it.Ok,
			LatencyMs: it.ElapsedMs, Resolution: res, CreatedAt: now,
		})
	}
	if len(out) == 0 {
		return nil
	}
	return s.speedSamples.Insert(ctx, out)
}

// applyHealth 纯函数: 把本次探测结果合并进上次健康快照(便于单测)。
// ok → 失败计数归零 / healthy / 解除停采; fail → 计数+1, 达阈值 → down+停采, 未达 → degraded(沿用原停采态)。
func applyHealth(prev *entity.SourceHealth, res CollectTestResult, threshold int, now int64) *entity.SourceHealth {
	h := &entity.SourceHealth{}
	if prev != nil {
		*h = *prev
	}
	h.CheckedAt = now
	h.UpdatedAt = now
	h.ApiCheckedAt = now // 本轮是采集测速(服务端 API)
	h.LastOk = res.Ok
	h.LatencyMs = res.LatencyMs
	h.BestMs = res.BestMs
	h.Films = res.Films
	h.PageCount = res.PageCount
	h.OkCount = res.OkCount
	h.Probes = res.Probes
	h.Message = res.Message
	// 目录大小/播放延时/样本 m3u8: 成功探测才更新, 失败保留上次(避免抖动把目录量清 0)
	if res.Total > 0 {
		h.Total = res.Total
	}
	if res.PlayLatencyMs > 0 {
		h.PlayLatencyMs = res.PlayLatencyMs
	}
	if res.SampleM3u8 != "" {
		h.SampleM3u8 = res.SampleM3u8
	}
	if res.Ok {
		h.ConsecutiveFails = 0
		h.Status = entity.HealthHealthy
		h.Suppressed = false // 自动恢复
		return h
	}
	h.ConsecutiveFails++
	if h.ConsecutiveFails >= threshold {
		h.Status = entity.HealthDown
		h.Suppressed = true
	} else {
		h.Status = entity.HealthDegraded // 未达阈值: 沿用原 Suppressed(首次失败为 false)
	}
	return h
}

// SampleM3u8For 取一条源当前可用的样本 m3u8(端侧播放测速的输入)。
// 样本必须新鲜: 存量样本对应的影片可能已下线, 端侧解析必失败造成假阴性 —— 故每次实时探测;
// 探测失败(源临时不可达)再回退健康表存量样本。
func (s *ManageService) SampleM3u8For(ctx context.Context, id string) (string, error) {
	src, err := s.sources.Get(ctx, id)
	if err != nil {
		return "", err
	}
	if pr, perr := s.prober.Probe(ctx, src); perr == nil && pr.SampleM3u8 != "" {
		// 顺手刷新健康表样本(best-effort, 失败不影响返回)
		if s.health != nil {
			if h, e := s.health.Get(ctx, id); e == nil && h != nil && h.SampleM3u8 != pr.SampleM3u8 {
				h.SampleM3u8 = pr.SampleM3u8
				h.UpdatedAt = time.Now().UnixMilli()
				_ = s.health.Upsert(ctx, h)
			}
		}
		return pr.SampleM3u8, nil
	}
	if s.health != nil {
		if h, err := s.health.Get(ctx, id); err == nil && h != nil && h.SampleM3u8 != "" {
			return h.SampleM3u8, nil
		}
	}
	return "", nil
}

// RecordPlayLatency 落库浏览器端播放测速结果(测播放回传): 只更新播放侧字段, 不动采集侧健康状态。
func (s *ManageService) RecordPlayLatency(ctx context.Context, id string, ms int64) error {
	if s.health == nil {
		return nil
	}
	now := time.Now().UnixMilli()
	prev, _ := s.health.Get(ctx, id)
	h := &entity.SourceHealth{}
	if prev != nil {
		*h = *prev
	}
	h.SourceId = id
	h.PlayLatencyWeb = ms
	h.PlayCheckedAt = now
	h.UpdatedAt = now
	if err := s.health.Upsert(ctx, h); err != nil {
		return err
	}
	// 每次测播放也存一条样本(2026-12-25, P90 统计用)。
	s.appendSpeedSamples(ctx, []entity.SourceSpeedSample{{
		SourceId: id, Kind: SpeedKindPlay, Ok: ms > 0, LatencyMs: ms, CreatedAt: now,
	}})
	return nil
}

// StartHealthScheduler 启动健康检查定时任务: 延迟首检后每 healthCheckInterval 跑一轮全量测速(写健康度→驱动自动停采/恢复)。
func (s *ManageService) StartHealthScheduler(ctx context.Context) {
	if s.health == nil {
		return
	}
	go func() {
		timer := time.NewTimer(healthInitialDelay)
		defer timer.Stop()
		select {
		case <-ctx.Done():
			return
		case <-timer.C:
		}
		s.runHealthCheck(ctx)
		ticker := time.NewTicker(healthCheckInterval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				s.runHealthCheck(ctx)
			}
		}
	}()
}

// RunHealthCheckOnce 由统一任务中心调度调用（Phase 2 收敛：不再自起 ticker）。
func (s *ManageService) RunHealthCheckOnce(ctx context.Context) { s.runHealthCheck(ctx) }

func (s *ManageService) runHealthCheck(ctx context.Context) {
	defer func() {
		if r := recover(); r != nil {
			log.Printf("health check panic: %v", r)
		}
	}()
	res, err := s.TestAllSources(ctx)
	if err != nil {
		log.Printf("scheduled health check: %v", err)
		return
	}
	// 测速样本滚动保留 30 天: 每轮巡检顺带清理过期样本(2026-12-25)。
	if s.speedSamples != nil {
		if n, e := s.speedSamples.DeleteBefore(ctx, time.Now().Add(-speedSampleRetention).UnixMilli()); e != nil {
			log.Printf("speed samples cleanup: %v", e)
		} else if n > 0 {
			log.Printf("speed samples cleanup: removed %d expired rows", n)
		}
	}
	okN := 0
	for _, r := range res {
		if r.Ok {
			okN++
		}
	}
	// 回传本次完成情况：正常/异常源数（历史记录"结果"列）
	taskcenter.Note("health", fmt.Sprintf("巡检 %d 个源：正常 %d，异常 %d",
		len(res), okN, len(res)-okN))
}

// ---- cron 任务(仅持久化; 调度注册在引擎里程碑接入) ----

func (s *ManageService) ListCrons(ctx context.Context) ([]entity.CronTask, error) {
	return s.crons.List(ctx)
}
func (s *ManageService) GetCron(ctx context.Context, id int64) (*entity.CronTask, error) {
	return s.crons.Get(ctx, id)
}
func (s *ManageService) UpsertCron(ctx context.Context, t *entity.CronTask) error {
	// 时间语义统一（2026-11-25）：以友好文本 schedule 为准。
	//   - 有 schedule：校验格式；
	//   - 只有旧 spec：尝试自动转换成 schedule（转不动直接报错，避免存进去后调度空转）。
	sched := strings.TrimSpace(t.Schedule)
	if sched == "" {
		if strings.TrimSpace(t.Spec) == "" {
			return fmt.Errorf("执行周期不能为空（如 every:30m / daily:04:00 / weekly:7 04:00）")
		}
		converted, ok := taskcenter.CronSpecToSchedule(t.Spec)
		if !ok {
			return fmt.Errorf("周期格式不支持：%q；请改用友好文本（every:30m / daily:04:00 / weekly:1 04:00 / monthly:1 04:00）", t.Spec)
		}
		sched = converted
	}
	if err := taskcenter.ValidateSchedule(sched); err != nil {
		return err
	}
	t.Schedule = sched
	return s.crons.Upsert(ctx, t)
}
func (s *ManageService) DeleteCron(ctx context.Context, id int64) error {
	return s.crons.Delete(ctx, id)
}

// ---- 分类 ----

// ListCategories 返回结构化分类树(顶级带 children), 与公开 /categories 同构。
// 修复: 原返回扁平列表, 但后台 FilmClassView 按 parent.children 渲染 → 子级永空、全平铺。
// 附带每分类在架影片数(后台展示用); 计数失败只降级为缺省(不连累整树)。
func (s *ManageService) ListCategories(ctx context.Context) ([]*entity.CategoryNode, error) {
	cats, err := s.category.All(ctx)
	if err != nil {
		return nil, err
	}
	tree := buildTree(cats)
	var pids, cids map[int64]int64
	if pids, cids, err = s.search.CountFilmsByCategory(ctx); err != nil {
		log.Printf("manage: 分类影片计数失败(降级为不显示): %v", err)
	} else {
		for _, node := range tree {
			// 顶级计数 = pids(子分类影片, pid 恒为父顶级 id) + cids(直挂影片, XML 源
			// /maccms type_id_1=0 写法下 pid=0 只有 cid) —— 与公开列表 (pid=X OR cid=X)
			// 同口径; 两侧值恒不同(pid≠cid), 相加不重复计数。
			v := pids[node.Id] + cids[node.Id]
			node.FilmCount = &v
			for _, ch := range node.Children {
				c := cids[ch.Id]
				ch.FilmCount = &c
			}
		}
	}
	return tree, nil
}

// UpsertCategory 保存分类(管理端)。三开关强制联动: filmVisible=false 时"影片整体不可见"
// 是最狠的一档, 本节点与全部子孙的 show/sidebar_show 必须一并置 false —— 影片都搜不到
// 列不出了, 导航入口就不允许还亮着(前端开关同步禁用置灰, 这里是服务端兜底)。
func (s *ManageService) UpsertCategory(ctx context.Context, c *entity.Category) error {
	// 服务端兜底: 前端有 trim 校验, 这里挡 API 直调 —— 空名分类会污染树节点。
	if strings.TrimSpace(c.Name) == "" {
		return domain.ErrInvalidArgument
	}
	if !c.FilmVisible {
		c.Show = false
		c.SidebarShow = false
	}
	if err := s.category.Upsert(ctx, c); err != nil {
		return err
	}
	if !c.FilmVisible {
		if err := s.cascadeHideDescendants(ctx, c.Id); err != nil {
			return err
		}
	}
	cache.InvalidateCategory(ctx)
	return nil
}

// cascadeHideDescendants 把 id 的全部子孙分类(树只有两级, 即直接子级)的
// show/sidebar_show 置 false —— 子级 filmVisible 不动(顶级 film_visible=0 时
// hiddenCats 的 pid NOT IN 已把子级影片全部剔除, 子级影片可见开关保留原值,
// 顶级恢复可见时子级行为不突变)。
func (s *ManageService) cascadeHideDescendants(ctx context.Context, id int64) error {
	cats, err := s.category.All(ctx)
	if err != nil {
		return err
	}
	for _, c := range cats {
		if c.Pid != id || (!c.Show && !c.SidebarShow) {
			continue
		}
		c.Show = false
		c.SidebarShow = false
		if err := s.category.Upsert(ctx, &c); err != nil {
			return err
		}
	}
	return nil
}

// DeleteCategory 删除分类。树只有两级: 级联先删直接子分类再删本节点(同事务) ——
// 只删单行会留下 pid 悬空的孤儿行, buildTree 会静默丢弃它们(公开导航与本页一起消失
// 但行残留, 永远无法再管理)。与前端确认文案「及其全部子分类将被永久删除」对齐。
func (s *ManageService) DeleteCategory(ctx context.Context, id int64) error {
	if err := s.tx.WithinTx(ctx, func(ctx context.Context) error {
		if err := s.category.DeleteByPid(ctx, id); err != nil {
			return err
		}
		return s.category.Delete(ctx, id)
	}); err != nil {
		return err
	}
	cache.InvalidateCategory(ctx)
	return nil
}

// ---- 文件 ----

func (s *ManageService) ListFiles(ctx context.Context, page repository.Page) ([]entity.FileInfo, int64, error) {
	return s.files.List(ctx, page.Normalize(39))
}
func (s *ManageService) DeleteFile(ctx context.Context, id int64) error {
	return s.files.Delete(ctx, id) // blob 清理 TODO(需 FileRepository.Get 拿 objectKey)
}

// ---- APK 版本 ----

// 版本渠道：0 = stable（全量，不配灰度名单）/ 1 = beta（灰度，可配名单）。
const (
	channelStable int8 = 0
	channelBeta   int8 = 1
)

// ListVersions 管理端版本列表。
//
// apkUrl 出参经 absolutizeAPK —— 跟客户端 `/app/version/latest` **同一个函数**：
// 管理端「下载 / 复制链接」拿到的就是客户端实际下载的那个绝对地址。
// 此前 list 直接回库值（根相对 `/filestore/apk/x.apk` 或裸 key），页面上拼不出可复制给手机/电脑的完整链接。
func (s *ManageService) ListVersions(ctx context.Context, page repository.Page) ([]entity.AppVersion, int64, error) {
	list, total, err := s.versions.List(ctx, page.Normalize(20))
	if err != nil {
		return nil, 0, err
	}
	// 输出另开一片：不就地改仓储层返回的底层数组（换仓储实现/加缓存后会被串到）。
	// 站点域名**整批只查一次**（原先每行调 absolutizeAPK → 20 条 20 次 site_config 查询）。
	out := make([]entity.AppVersion, 0, len(list))
	domain := ""
	domainFetched := false
	for i := range list {
		v := list[i]
		if !domainFetched && apkNeedsDomain(v.ApkUrl) {
			domain = siteDomainForAPK(ctx, s.siteCfg)
			domainFetched = true
		}
		if abs := absolutizeAPKWith(&v, domain); abs != &v {
			v = *abs
		}
		out = append(out, v)
	}
	return out, total, nil
}

// CreateVersion 新建一条 APK 版本记录。
//
// <p>**必须校验**：客户端只按 `versionCode` 比大小、只认非空 `apkUrl`，一条坏记录会静默失效 ——
// versionCode 撞号/回退 ⇒ 永远不提示；apkUrl 空 ⇒ UpdateDecider 直接不提示；
// versionName 空 ⇒ 弹窗标题变成一串数字。三种都是"发版了但用户升不上去"，
// 所以在写入这一处拦掉，而不是留给客户端兜底。
func (s *ManageService) CreateVersion(ctx context.Context, v *entity.AppVersion) error {
	if v == nil {
		return domain.ErrInvalidArgument
	}
	if v.Channel != 0 && v.Channel != 1 {
		return domain.ErrInvalidArgument
	}
	v.VersionName = strings.TrimSpace(v.VersionName)
	v.ApkUrl = strings.TrimSpace(v.ApkUrl)
	v.Md5 = strings.ToLower(strings.TrimSpace(v.Md5))
	v.Whitelist = normalizeWhitelist(v.Whitelist)
	if v.VersionCode <= 0 || v.VersionName == "" || v.ApkUrl == "" {
		return domain.ErrInvalidArgument
	}
	// md5 选填；写了就必须是 32 位十六进制（写错 = 客户端缓存校验永远不过 → 每次都重新下载）
	if v.Md5 != "" && !isMD5Hex(v.Md5) {
		return domain.ErrInvalidArgument
	}
	// 同渠道不允许出现"不比自己现有最大号更大"的记录：客户端按 versionCode 单调递增判定，
	// 撞号或回退的记录永远拿不到更新提示（写进去只是垃圾数据）。
	latest, err := s.versions.Latest(ctx, v.Channel)
	if err != nil && !errors.Is(err, domain.ErrNotFound) {
		return err
	}
	if latest != nil && v.VersionCode <= latest.VersionCode {
		return domain.ErrInvalidArgument
	}
	// 版本新旧一律按 versionkey 的统一 key 判（版本号前三段各补 3 位 + 构建号补 4 位，2026-12-28 用户口径）：
	// 新记录必须严格大于该渠道当前最新版本（版本号小的直接拒；版本号相同则要求构建号更大）。
	if latest != nil && versionkey.CompareVersion(v.VersionName, v.VersionCode, latest.VersionName, latest.VersionCode) <= 0 {
		return domain.ErrInvalidArgument
	}
	// 2026-12-28 用户口径：**全量渠道（stable）不配灰度名单** ——
	// 渠道 0 本来就对所有客户端可见，带名单只会在「同渠道同名单同时只 1 条生效」的组规则下
	// 把同一个渠道劈成互不可见的几组；灰度只在 beta 渠道做（要灰度就发 beta）。
	if v.Channel == channelStable && len(v.Whitelist) > 0 {
		return domain.ErrInvalidArgument
	}
	// 2026-12-28 用户口径：**beta（灰度）必须有白名单** ——
	// 灰度发布就是「只给名单内的登录用户看」，空名单等于不经白名单直接全量，那是 stable 的语义。
	if v.Channel == channelBeta && len(v.Whitelist) == 0 {
		return domain.ErrInvalidArgument
	}
	// 2026-12-28：发布的新版本默认**生效**；同 (channel + 灰度名单) 组里旧的生效版本自动失效
	// （「每个渠道+灰度名单同一时间只有 1 个处于生效状态」）。
	v.Active = true
	if err := s.versions.Create(ctx, v); err != nil {
		return err
	}
	if err := s.deactivateVersionGroup(ctx, v.Channel, v.Whitelist, v.Id); err != nil {
		return err
	}
	return s.deactivateGrayBelowFull(ctx, v.Channel, v.VersionName, v.VersionCode, v.Id)
}

// SetVersionActive 手动控制一条版本的 生效 / 失效（2026-12-28，同日晚间收紧）。
//
// 设为生效：**必须该 (channel + 灰度名单) 组里当前没有生效版本** —— 有则直接拒
// （domain.ErrVersionActiveExists → 409），让操作者先把当前生效的那条设为失效，
// 再让旧版生效（2026-12-28 用户：「必须在当前没有生效的数据，才能让旧数据生效」）。
// 以前这里会默默把同组旧的顶失效，与用户要的「手动两步」不一致，已改成拒。
// 跨渠道的全量优先仍保留：stable 生效后，beta 里不高于它的灰度版本自动失效。
// 设为失效：只把它自己置 0（允许该组一时间没有生效版本，等着手动再挑一条旧的生效）。
func (s *ManageService) SetVersionActive(ctx context.Context, id int64, active bool) error {
	v, err := s.versions.Get(ctx, id)
	if err != nil {
		return err
	}
	if active {
		// 同组（同 channel + 同灰度名单）已有生效版本 → 拒，不默默顶掉它
		actives, err := s.versions.ListActive(ctx, v.Channel)
		if err != nil {
			return err
		}
		want := whitelistGroupKey(v.Whitelist)
		for _, a := range actives {
			if a.Id == v.Id || whitelistGroupKey(a.Whitelist) != want {
				continue
			}
			return domain.ErrVersionActiveExists
		}
		if err := s.deactivateGrayBelowFull(ctx, v.Channel, v.VersionName, v.VersionCode, v.Id); err != nil {
			return err
		}
	}
	return s.versions.SetActive(ctx, id, active)
}

// UpdateVersionChangelog 只改一条版本的「更新说明」（2026-12-28 用户：允许编辑版本的说明）。
func (s *ManageService) UpdateVersionChangelog(ctx context.Context, id int64, changelog string) error {
	if _, err := s.versions.Get(ctx, id); err != nil {
		return err
	}
	return s.versions.UpdateChangelog(ctx, id, strings.TrimSpace(changelog))
}

// deactivateVersionGroup 把同 (channel + 灰度名单) 组里除 exceptID 之外的生效版本全部置失效。
func (s *ManageService) deactivateVersionGroup(ctx context.Context, channel int8, wl entity.StringSlice, exceptID int64) error {
	actives, err := s.versions.ListActive(ctx, channel)
	if err != nil {
		return err
	}
	want := whitelistGroupKey(wl)
	for _, a := range actives {
		if a.Id == exceptID {
			continue
		}
		if whitelistGroupKey(a.Whitelist) != want {
			continue
		}
		if err := s.versions.SetActive(ctx, a.Id, false); err != nil {
			return err
		}
	}
	return nil
}

// deactivateGrayBelowFull 全量渠道（stable）出现**不低于**某个灰度版本的版本后，beta 渠道里那些
// 「小于或等于」它的生效版本自动失效（2026-12-28 用户：稳定版本也顶掉灰度，同号时全量优先）。
//
// 大小一律按 versionkey（版本号 + 构建号拼成的统一 key）判；
// 只有真正比全量更新的灰度版本（版本号更大，或同版本号且构建号更大）保留。
// 方向是单向的：只有 stable 能顶掉 beta，beta 发多少都不会顶掉 stable 的全量版本。
func (s *ManageService) deactivateGrayBelowFull(ctx context.Context, channel int8, versionName string, versionCode int, exceptID int64) error {
	if channel != channelStable || versionCode <= 0 {
		return nil
	}
	gray, err := s.versions.ListActive(ctx, channelBeta)
	if err != nil {
		return err
	}
	for _, a := range gray {
		if a.Id == exceptID {
			continue
		}
		// 灰度版本比全量还新（按版本号+构建号）→ 保留
		if versionkey.CompareVersion(versionName, versionCode, a.VersionName, a.VersionCode) < 0 {
			continue
		}
		if err := s.versions.SetActive(ctx, a.Id, false); err != nil {
			return err
		}
	}
	return nil
}

// normalizeWhitelist 白名单规整：去空白、去空项、去重、升序（同组比较与落库都用这一份）。
func normalizeWhitelist(w entity.StringSlice) entity.StringSlice {
	out := make(entity.StringSlice, 0, len(w))
	for _, x := range w {
		t := strings.TrimSpace(x)
		if t == "" {
			continue
		}
		out = append(out, t)
	}
	sort.Strings(out)
	// 去重（已排序，相邻比较即可）
	uniq := out[:0]
	for i, x := range out {
		if i > 0 && x == out[i-1] {
			continue
		}
		uniq = append(uniq, x)
	}
	return uniq
}

// whitelistGroupKey 「渠道+灰度名单」分组的组内键：名单按集合比较（顺序无关、空白无关）。
func whitelistGroupKey(w entity.StringSlice) string {
	return strings.Join(normalizeWhitelist(w), ",")
}

// ---- 用户(委派 UserService) ----

// CreateUser 管理员建号(可选 email; 手工建号不强制验证邮箱)。
func (s *ManageService) CreateUser(ctx context.Context, name, password string, role int, email string) (*entity.User, error) {
	return s.users.CreateUser(ctx, name, password, role, email)
}
func (s *ManageService) ListUsers(ctx context.Context, keyword string, page repository.Page) ([]entity.User, int64, error) {
	return s.users.ManageListUsers(ctx, keyword, page)
}

// ---- 影片管理 ----

func (s *ManageService) SearchFilms(ctx context.Context, spec repository.FilterSpec, page repository.Page) (CardPage, error) {
	page = page.Normalize(20)
	// 有关键字 → 走 FULLTEXT 检索(与公开搜索同口径); 否则按分类/筛选条件过滤。
	var (
		list  []entity.MovieSearch
		total int64
		err   error
	)
	if kw := strings.TrimSpace(spec.Keyword); kw != "" {
		// 管理端口径: IncludeHidden 由 handler 恒置 true —— 后台列表/搜索不过滤影片可见性。
		// sort 透传(空回退热度, 与无关键字路径 defaultSort 同口径), 保证有无关键词排序一致。
		sort := spec.Sort
		if sort == "" {
			sort = "hot"
		}
		list, total, err = s.search.SearchKeyword(ctx, kw, spec.Deleted, spec.IncludeHidden, sort, page)
	} else {
		list, total, err = s.search.Filter(ctx, spec, page)
	}
	if err != nil {
		return CardPage{}, err
	}
	return CardPage{List: list, Total: total, Page: page}, nil
}

// CountSources 一批影片各自的「详情页可切线路数」(管理列表"源数"列)。
// 口径对齐 FilmDetail/公开 assembleSources: 主源行(mid 命中) ∪ 补充源行(match_key 命中),
// 按 (site_id, play_from) 去重。键集 = hash(片名) ∪ hash(豆瓣ID)(与 assembleSources 完全一致) ——
// 补充源的片名键用的是**源站侧片名**, 与本地正名归一化失败时只有豆瓣键能关联上,
// 只查名字键会低估(2026-11-07 审查修复); movie_search 无 db_id 列, 经 DbIdsByMids 补取。
// 旧口径(只 GROUP BY mid)在 74% 源行 mid=NULL 的数据形态下几乎恒报 1(生产实测修复)。
// 空入参返回空表, 查询失败返回错误由调用方降级(列表按 0/"—" 显示, 不拖垮列表)。
func (s *ManageService) CountSources(ctx context.Context, films []entity.MovieSearch) (map[int64]int, error) {
	out := make(map[int64]int, len(films))
	if len(films) == 0 {
		return out, nil
	}
	mids := make([]int64, 0, len(films))
	for _, f := range films {
		mids = append(mids, f.Mid)
	}
	dbIds, err := s.movie.DbIdsByMids(ctx, mids)
	if err != nil {
		return nil, err
	}
	// 每片自己的键集(名字键 + 豆瓣键), 顺序对齐 films 供匹配循环使用。
	filmKeys := make([][]string, len(films))
	keys := make([]string, 0, 2*len(films))
	for i, f := range films {
		filmKeys[i] = make([]string, 0, 2)
		if f.Name != "" {
			k := domain.GenerateHashKey(f.Name)
			filmKeys[i] = append(filmKeys[i], k)
			keys = append(keys, k)
		}
		if dbId := dbIds[f.Mid]; dbId > 0 {
			k := domain.GenerateHashKey(dbId)
			filmKeys[i] = append(filmKeys[i], k)
			keys = append(keys, k)
		}
	}
	rows, err := s.play.ListSlimByMidsOrKeys(ctx, mids, keys)
	if err != nil {
		return nil, err
	}
	// 行按 mid / match_key 分桶; 同名影片共享 key 桶(与详情装配同行为, 每片独立计数)。
	byMid := make(map[int64][]repository.SlimSourceRow, len(mids))
	byKey := make(map[string][]repository.SlimSourceRow, len(keys))
	for _, r := range rows {
		if r.Mid != nil {
			byMid[*r.Mid] = append(byMid[*r.Mid], r)
		}
		byKey[r.MatchKey] = append(byKey[r.MatchKey], r)
	}
	for i, f := range films {
		seen := make(map[string]struct{}, 8)
		for _, r := range byMid[f.Mid] {
			seen[r.SiteId+"\x00"+r.PlayFrom] = struct{}{}
		}
		for _, k := range filmKeys[i] {
			for _, r := range byKey[k] {
				seen[r.SiteId+"\x00"+r.PlayFrom] = struct{}{}
			}
		}
		out[f.Mid] = len(seen)
	}
	return out, nil
}

// GetFilm 后台读取单部影片; 含已软删(后台要能看到并恢复它们)。
func (s *ManageService) GetFilm(ctx context.Context, mid int64) (*entity.Movie, error) {
	return s.movie.GetByMidIncludingDeleted(ctx, mid)
}

// ManageFilmSource 后台影片详情的单个播放源(按 siteId+playFrom 去重后的一条线路)。
// ManageSourceRow 一条源行的行级视图（后台「重复源行」排障用）。
//
// 为什么需要它：同一 (站点, playFrom) 可能有**多行**源行（唯一键含 match_key，
// 上游改名/双写副本都会留下多行），而装配只采纳其中一条。此前后台与前台共用
// 「先到先得」，被丢弃的行在后台**完全不可见** —— 排障时看不到那条 92 集的真身，
// 也就无从判断该删哪条。
type ManageSourceRow struct {
	RowId        int64  `json:"rowId"`
	MatchKey     string `json:"matchKey"`
	DupCopy      int8   `json:"dupCopy"` // 0=片名键(主份) 1=豆瓣键(副本)；注意存量有误标，见文档
	SourceVodId  int64  `json:"sourceVodId"`
	EpisodeCount int    `json:"episodeCount"`
	UpdatedAt    int64  `json:"updatedAt"`
	// Chosen 该行是否被采纳（= 前台装配会用到的那条）。一组里恒有且仅有一条为 true。
	Chosen bool `json:"chosen"`
}

type ManageFilmSource struct {
	SiteId   string `json:"siteId"`
	SiteName string `json:"siteName"` // 采集源维护名(缺省回退 siteId)
	PlayFrom string `json:"playFrom"`
	Master   bool   `json:"master"` // 该源是否主站
	// SourceVodId 采纳行的源站影片 id(0=旧行未知)。后台「重采」弹窗可直接按它精确采,
	// 不必再按片名重搜(片名写法与源站不一致时按名搜常搜不到)。
	SourceVodId int64            `json:"sourceVodId"`
	Episodes    []entity.Episode `json:"episodes"`
	// Rows 仅在**该 (站点, playFrom) 有多行**时下发（单行不占体积）；
	// 顺序按「采纳行在前，其余按 id 升序」，前端据此渲染「重复源行」区块。
	Rows []ManageSourceRow `json:"rows,omitempty"`
}

// ManageFilmDetail 后台影片详情: 影片主体 + 全部源与集(实时读库, 不走公开缓存)。
type ManageFilmDetail struct {
	Movie   entity.Movie       `json:"movie"`
	Sources []ManageFilmSource `json:"sources"`
}

// FilmDetail 后台影片详情: 主站(按 mid) + 各补充源(按 match_key 命中)装配所有源与集, 实时读库。
// 与公开 assembleSources 同口径但不缓存、不排延时, 便于采集后立即查看。
func (s *ManageService) FilmDetail(ctx context.Context, mid int64) (*ManageFilmDetail, error) {
	m, err := s.movie.GetByMidIncludingDeleted(ctx, mid)
	if err != nil {
		return nil, err
	}
	rows, err := s.play.ListByMid(ctx, mid)
	if err != nil {
		return nil, err
	}
	keys := []string{domain.GenerateHashKey(m.Name)}
	if m.DbId > 0 {
		keys = append(keys, domain.GenerateHashKey(m.DbId))
	}
	matched, err := s.play.GetByMatchKeys(ctx, "", keys)
	if err != nil {
		return nil, err
	}
	// 采集源元信息: siteId → 维护名 + 是否主站
	srcMeta := map[string]entity.CollectSource{}
	if all, e := s.sources.List(ctx, false); e == nil {
		for _, c := range all {
			srcMeta[c.Id] = c
		}
	}

	// 先按 (站点, playFrom) 分组收集**全部**行，再每组择优 —— 与前台 assembleSources 同口径。
	// 排序选择逻辑单点复用 playLineBetter（见 film_service.go），避免后台/前台各行一套。
	selfKeys := make(map[string]struct{}, len(keys))
	for _, k := range keys {
		selfKeys[k] = struct{}{}
	}
	groups := make(map[string][]entity.MoviePlaySource, len(rows)+len(matched))
	order := make([]string, 0, len(rows)+len(matched))
	add := func(ps entity.MoviePlaySource) {
		dedup := ps.SiteId + "\x00" + ps.PlayFrom
		if _, ok := groups[dedup]; !ok {
			order = append(order, dedup)
		}
		groups[dedup] = append(groups[dedup], ps)
	}
	for _, r := range rows {
		add(r)
	}
	for _, r := range matched {
		add(r)
	}

	out := make([]ManageFilmSource, 0, len(order))
	for _, dedup := range order {
		g := groups[dedup]
		best := 0
		for i := 1; i < len(g); i++ {
			if playLineBetter(srcRowLine(g[i]), srcRowLine(g[best]), selfKeys) {
				best = i
			}
		}
		ps := g[best]
		meta, ok := srcMeta[ps.SiteId]
		name := ps.SiteId
		master := false
		if ok {
			if meta.Name != "" {
				name = meta.Name
			}
			master = meta.Grade == entity.GradeMaster
		}
		src := ManageFilmSource{
			SiteId: ps.SiteId, SiteName: name, PlayFrom: ps.PlayFrom, Master: master,
			SourceVodId: ps.SourceVodID, Episodes: ps.Episodes,
		}
		if len(g) > 1 {
			// 多行才带明细：采纳行排最前，其余按 id 升序（id 升序 = 库里"先到"的自然顺序，便于对照现象）。
			src.Rows = make([]ManageSourceRow, 0, len(g))
			src.Rows = append(src.Rows, manageRowOf(ps, true))
			rest := make([]entity.MoviePlaySource, 0, len(g)-1)
			for i, x := range g {
				if i != best {
					rest = append(rest, x)
				}
			}
			sort.Slice(rest, func(i, j int) bool { return rest[i].Id < rest[j].Id })
			for _, x := range rest {
				src.Rows = append(src.Rows, manageRowOf(x, false))
			}
		}
		out = append(out, src)
	}
	return &ManageFilmDetail{Movie: *m, Sources: out}, nil
}

// srcRowLine 把源行包成 playLine，供 playLineBetter 复用（只需判据用到的四个字段）。
func srcRowLine(ps entity.MoviePlaySource) playLine {
	return playLine{
		View:      PlaySourceView{Episodes: ps.Episodes},
		MatchKey:  ps.MatchKey,
		DupCopy:   ps.DupCopy,
		UpdatedAt: ps.UpdatedAt,
	}
}

func manageRowOf(ps entity.MoviePlaySource, chosen bool) ManageSourceRow {
	return ManageSourceRow{
		RowId:        ps.Id,
		MatchKey:     ps.MatchKey,
		DupCopy:      ps.DupCopy,
		SourceVodId:  ps.SourceVodID,
		EpisodeCount: len(ps.Episodes),
		UpdatedAt:    ps.UpdatedAt,
		Chosen:       chosen,
	}
}

// DeletePlaySourceRow 删一条「重复源行」。仅允许删**同组多行中未被采纳**的那条。
//
// 为什么限制这么死：这些行不是垃圾，而是「同一站点同一线路的历史键行」——
// 上游改名/换片都会留下一条。删错就是把该片唯一的播放源删掉。
// 故服务端重新算一遍组内最优：单行组拒绝、采纳行拒绝，只放行冗余行。
//
// 删除顺序：先删派生表（epid），再删源行，最后失效详情/播放缓存 ——
// 反过来的话，删完源行但派生表残留会留下孤儿行（派生表按 src_row_id 挂）。
func (s *ManageService) DeletePlaySourceRow(ctx context.Context, mid, rowId int64) error {
	if mid <= 0 || rowId <= 0 {
		return domain.ErrInvalidArgument
	}
	m, err := s.movie.GetByMidIncludingDeleted(ctx, mid)
	if err != nil {
		return err
	}
	// 候选集必须与后台**展示**的集一致：详情页的 sources 来自 ListByMid（mid 有值）
	// **加上** GetByMatchKeys（附属站行 mid 为 NULL）。只用 ListByMid 的话，
	// 后台能看到附属行的重复组、点删除却报「源行不属于影片」—— 看得见删不掉。
	rows, err := s.play.ListByMid(ctx, mid)
	if err != nil {
		return err
	}
	keys := []string{domain.GenerateHashKey(m.Name)}
	if m.DbId > 0 {
		keys = append(keys, domain.GenerateHashKey(m.DbId))
	}
	matched, err := s.play.GetByMatchKeys(ctx, "", keys)
	if err != nil {
		return err
	}
	all := make([]entity.MoviePlaySource, 0, len(rows)+len(matched))
	all = append(all, rows...)
	// 去重：主站行与 matched 可能重叠（同 id 已出现过就不再追加）
	seenID := make(map[int64]struct{}, len(rows))
	for _, r := range rows {
		seenID[r.Id] = struct{}{}
	}
	for _, r := range matched {
		if _, ok := seenID[r.Id]; ok {
			continue
		}
		// match_key 是**片名哈希**，同名不同片会共享它 ⇒ 这里可能混进**别的影片**的行。
		// 删除是破坏性操作，只认「本片拥有的行」：
		//   - mid 等于本片：本片自己的行；
		//   - mid 为 NULL：附属站行，靠 match_key 挂到本片（后台也把它当本片的源展示）——
		//     它是共享的，删了会影响所有挂到同一键的影片，故前端确认框会提示这一点。
		// mid 有值且不等于本片 → 明确属于别的片，绝不纳入候选（否则能借本片删别人的源）。
		if r.Mid != nil && *r.Mid != mid {
			continue
		}
		all = append(all, r)
	}
	var group []entity.MoviePlaySource
	var target *entity.MoviePlaySource
	for i := range all {
		if all[i].Id == rowId {
			target = &all[i]
			group = nil
			for j := range all {
				if all[j].SiteId == all[i].SiteId && all[j].PlayFrom == all[i].PlayFrom {
					group = append(group, all[j])
				}
			}
			break
		}
	}
	if target == nil {
		return fmt.Errorf("源行 %d 不属于影片 %d: %w", rowId, mid, domain.ErrInvalidArgument)
	}
	if len(group) <= 1 {
		return fmt.Errorf("该源只有这一条源行，删除会让影片失去该源: %w", domain.ErrInvalidArgument)
	}
	// 允许删「当前生效行」：择优只是**算法判断**，不代表内容正确 ——
	// 实测里有「上游同一 vodId 换片」（文武 → 文武2026）的情况，被选中的那条
	// 未必是运营想要的那条。删掉后同组剩下那条自动接管，故这里只守「不能删空组」
	// （上一条 len(group) <= 1），不限制删哪一条。
	// 前端会据此在确认框里点明「删除后将改用剩余的 X 集那条」。
	if _, err := s.play.DeleteEpidByRowIDs(ctx, []int64{rowId}); err != nil {
		return err
	}
	n, err := s.play.DeleteByID(ctx, rowId)
	if err != nil {
		return err
	}
	if n == 0 {
		return domain.ErrNotFound
	}
	cache.InvalidateMovie(ctx, mid)
	return nil
}

// AddFilm 手动新增/编辑影片: 事务双写 movie + movie_search(mid 缺省用毫秒时间戳), 失效相关缓存。
func (s *ManageService) AddFilm(ctx context.Context, m *entity.Movie) (int64, error) {
	if m.Name == "" {
		return 0, domain.ErrInvalidArgument
	}
	if m.Mid == 0 {
		m.Mid = time.Now().UnixMilli()
	}
	err := s.tx.WithinTx(ctx, func(ctx context.Context) error {
		if err := s.movie.Upsert(ctx, m); err != nil {
			return err
		}
		return s.search.Upsert(ctx, domain.ProjectMovieToSearch(m))
	})
	if err != nil {
		return 0, err
	}
	cache.InvalidateMovie(ctx, m.Mid)
	return m.Mid, nil
}

// SoftDeleteFilm 软删影片: 事务双写 movie + movie_search 的 deleted_at, 再失效内容缓存。
// 不做物理删除 —— 采集源随时会把同一部片再推一遍, 物理删早晚会被长回来;
// 打标记后公开读路径立刻看不到它, 后台可在回收站恢复。
func (s *ManageService) SoftDeleteFilm(ctx context.Context, mid int64) error {
	if mid <= 0 {
		return domain.ErrInvalidArgument
	}
	at := time.Now().UnixMilli()
	err := s.tx.WithinTx(ctx, func(ctx context.Context) error {
		// 先判存在性。SoftDelete 对不存在的 mid 是"0 行受影响", 但 0 行同样可能来自
		// "本来就已经删过了" —— 光看影响行数分不清这两种情况(MySQL affected_rows 是
		// 实际变更行数), 于是以前对一笔都不存在的 mid 也返回成功, 前端照样弹"已删除"。
		if _, err := s.movie.GetByMidIncludingDeleted(ctx, mid); err != nil {
			return err // 不存在 → ErrMovieNotFound → 404
		}
		if err := s.movie.SoftDelete(ctx, mid, at); err != nil {
			return err
		}
		return s.search.SoftDelete(ctx, mid, at)
	})
	if err != nil {
		return err
	}
	cache.InvalidateMovie(ctx, mid)
	cache.InvalidateAfterCollect(ctx) // 列表/分类页/标签/推荐都受影响, 按变更片处理
	return nil
}

// RestoreFilm 恢复被软删的影片, 与 SoftDeleteFilm 对称。
func (s *ManageService) RestoreFilm(ctx context.Context, mid int64) error {
	if mid <= 0 {
		return domain.ErrInvalidArgument
	}
	err := s.tx.WithinTx(ctx, func(ctx context.Context) error {
		// 同 SoftDeleteFilm: 先判存在, 否则对不存在的 mid 也报"恢复成功"。
		if _, err := s.movie.GetByMidIncludingDeleted(ctx, mid); err != nil {
			return err
		}
		if err := s.movie.Restore(ctx, mid); err != nil {
			return err
		}
		return s.search.Restore(ctx, mid)
	})
	if err != nil {
		return err
	}
	cache.InvalidateMovie(ctx, mid)
	cache.InvalidateAfterCollect(ctx)
	return nil
}
