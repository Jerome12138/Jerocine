// Command server 是重构后后端入口(组合根)。
// 启动流程: Config(fail-fast) → MySQL/Redis → blob → repository → service/engine → handler → /api/v1 → cron → 监听。
// 含 -healthcheck 子命令: 供 distroless 容器 healthcheck 调用(镜像内无 curl/wget)。
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/redis/go-redis/v9"
	"gorm.io/gorm"

	"server/internal/bloburl"
	"server/internal/cache"
	"server/internal/config"
	"server/internal/danmu"
	"server/internal/douban"
	"server/internal/geoip"
	"server/internal/handler"
	"server/internal/live"
	"server/internal/platform/auth"
	"server/internal/platform/blobstore"
	"server/internal/platform/db"
	repomysql "server/internal/repository/mysql"
	"server/internal/router"
	"server/internal/service"
	"server/internal/spider"
	"server/internal/tmdb"
)

func main() {
	healthcheck := flag.Bool("healthcheck", false, "内部健康探针: GET /healthz, 200 退出 0 否则 1")
	flag.Parse()
	if *healthcheck {
		os.Exit(runHealthcheck())
	}

	cfg := config.Load()
	log.Printf("starting: %s", cfg.String())

	// blob 存储只存裸 key, 出参按 BLOB_BASE_URL 拼基址(详见 internal/bloburl)。
	// 换对外路径/独立域(CDN)只需改这一处配置, 无需改写数据库存量 URL。
	bloburl.SetBase(cfg.Blob.BaseURL)

	app, err := buildApp(cfg)
	if err != nil {
		log.Fatalf("启动失败: %v", err)
	}

	// 优雅停机根 ctx: SIGTERM/SIGINT 取消 → 采集在跑轮次快速收尾、后台调度停止接新活。
	// docker stop / compose up -d --build 重建容器时走这条路径, 部署不再需要手动暂停采集。
	rootCtx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()

	gin.SetMode(gin.ReleaseMode)
	r := gin.New()
	// 信任内网反代(生产: nginx 容器, docker 私有网段)。gin 默认信任所有代理会取 XFF 最左值,
	// 伪造 X-Forwarded-For 即可绕过登录限流(ClientIP 可控)。XFF 用 $proxy_add_x_forwarded_for
	// 追加模式: 真实直连 IP 落在伪造值右侧, 从右向左取第一个非受信地址即真实客户端。
	if err := r.SetTrustedProxies([]string{"127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"}); err != nil {
		log.Printf("SetTrustedProxies: %v", err)
	}
	r.GET("/livez", func(c *gin.Context) { c.String(http.StatusOK, "ok") })
	r.GET("/healthz", app.health)
	r.Static(cfg.Blob.BaseURL, cfg.Blob.LocalDir) // 本地图片访问(生产由 nginx 托管)

	// 组合根自检：这些字段漏赋值时，症状是"启动后某个 goroutine/启动调用 panic"（2026-11-26
	// app.taskCenter 漏填 → NormalizeCronSchedules 空指针 → 发布后容器反复重启）。宁可启动即停、
	// 打一行能直接定位的日志，也不要带病运行。
	if app.taskCenter == nil || app.handlers == nil || app.spiderSvc == nil || app.userSvc == nil {
		log.Fatalf("组合根装配缺失: taskCenter=%v handlers=%v spider=%v user=%v",
			app.taskCenter == nil, app.handlers == nil, app.spiderSvc == nil, app.userSvc == nil)
	}

	router.Register(r, app.handlers, app.userSvc, cfg)

	// 后台调度统一挂 rootCtx; 采集服务额外注入根 ctx 供手动触发/定时任务派生。
	app.spiderSvc.SetBaseCtx(rootCtx)
	// 服务重启: 把上一轮遗留的 running 台账行标记为中断(避免幽灵"运行中"任务)。
	app.handlers.Tasks.MarkInterrupted(rootCtx)
	// 同理收拾采集 job 进度 hash: 进程一停轮次就没了, Redis 里 running/paused 的行必须标成中断,
	// 否则页面永远显示"在跑"、维护窗口 resume 还会把它翻回 running 变成更顽固的幽灵。
	// （与台账 MarkInterrupted 同一口径：单实例部署假设，见 deploy/README。）
	if n, err := cache.JobMarkInterrupted(rootCtx); err != nil {
		log.Printf("[boot] 遗留采集任务标中断失败: %v", err)
	} else if n > 0 {
		log.Printf("[boot] 已把 %d 个遗留的采集任务标记为「服务重启中断」", n)
	}
	// 2026-11-25：采集定时任务的调度已并入统一任务中心（时间语义统一为友好文本）。
	// 启动时先幂等转换存量 spec → schedule，再由 taskCenterSched 统一调度。
	// app.spiderSvc.StartScheduler(rootCtx) // 保留便于回滚
	app.taskCenter.NormalizeCronSchedules(rootCtx)
	// 启动采集源健康检查定时任务(默认 1h, 写健康度 → 自动停采/恢复死源)
	// app.handlers.Manage.StartHealthScheduler(rootCtx) // 同上：改由任务中心调度（RunHealthCheckOnce）
	// 启动 TMDB 横图回填 worker(未配置 key 时为 no-op)
	// app.backdropSvc.Start(rootCtx) // 同上：改由任务中心调度（SweepOnce）
	// app.yearVerifySvc.Start(rootCtx) // 同上：改由任务中心调度（RunOnce，每 30 分钟）
	// 启动榜单热度刷新调度(每日 04:00 拉豆瓣榜单 → hot_rank/hot_score)
	// app.hotSvc.Start(rootCtx) // 同上：改由任务中心调度（SweepOnce）
	// 域名替换：每日拉取公告（**只入库**，不执行任何替换；执行动作由人工触发）
	// Phase 2（2026-11-25）：内置任务调度收敛到统一任务中心 —— 下面这些各自的 ticker 已停用，
	// 由 taskCenterSched 按 schedule 触发（保留方法便于回滚）。
	// app.filmSvc.StartDomainRuleFetcher(rootCtx)
	service.NewTaskScheduler(app.taskCenter).Start(rootCtx)
	// 每周一 04:00 刷新豆瓣评分（近半年 + 历史欠账，限量）
	// app.filmSvc.StartDoubanScoreSync(rootCtx) // 同上：改由任务中心调度

	// 超时收敛: 无超时的 Server 可被慢连接(slowloris)长期占住 fd。
	// ReadHeaderTimeout 短; Read/Write 长于最坏请求(弹幕聚合 30s 上游/大图上传); Idle 收敛 keep-alive。
	srv := &http.Server{
		Addr:              ":" + cfg.ServerPort,
		Handler:           r,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       120 * time.Second,
		WriteTimeout:      120 * time.Second,
		IdleTimeout:       90 * time.Second,
	}
	serveErr := make(chan error, 1)
	go func() {
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			serveErr <- err
		}
	}()
	log.Printf("listening on :%s", cfg.ServerPort)

	select {
	case err := <-serveErr:
		log.Fatalf("server exited: %v", err)
	case <-rootCtx.Done():
		// 停机序列: 先让 HTTP 在途请求收尾, 再等采集协程退出。总预算 30s
		// (< compose stop_grace_period 40s), 超时部分交进程退出兜底 ——
		// 单条落库是事务, 被中断的页记失败台账由补采接管, 数据不会坏。
		log.Printf("收到退出信号, 优雅停机中(HTTP 收尾 + 采集任务收尾)...")
		deadline := time.Now().Add(30 * time.Second)
		shutdownCtx, cancel := context.WithDeadline(context.Background(), deadline)
		defer cancel()
		if err := srv.Shutdown(shutdownCtx); err != nil {
			log.Printf("http shutdown: %v", err)
		}
		if app.spiderSvc.WaitJobs(shutdownCtx) {
			log.Printf("采集任务已全部收尾")
		} else {
			log.Printf("采集任务收尾超时, 进程退出兜底(中断页已记失败台账)")
		}
		log.Printf("bye")
	}
}

// App 组合根容器。
type App struct {
	gdb           *gorm.DB
	cacheRdb      *redis.Client
	coordRdb      *redis.Client
	userSvc       *service.UserService
	spiderSvc     *service.SpiderService
	backdropSvc   *service.BackdropService
	yearVerifySvc *service.YearVerifyService
	filmSvc       *service.FilmService
	hotSvc        *service.HotService
	taskCenter    *service.TaskCenterService
	handlers      *handler.Handlers
}

func buildApp(cfg *config.Config) (*App, error) {
	gdb, err := db.InitMySQL(cfg.MySQLDSN)
	if err != nil {
		return nil, fmt.Errorf("init mysql: %w", err)
	}
	// 派生**写**专用连接（会话级 `sql_log_bin=0`，2026-11-13）：派生表可重建 ⇒ 不记 binlog 安全，
	// 而它写量最大（整源行 DELETE+INSERT / 全量 rebuild）是 binlog 主要来源。
	// **失败即降级**为主连接（只记日志）：本特性只优化 binlog 体积，绝不阻断派生。
	deriveDB, derr := db.InitMySQLNoBinlog(cfg.MySQLDSN)
	if derr != nil {
		log.Printf("[warn] derive 连接（sql_log_bin=0）打开失败，派生写将照常记 binlog: %v", derr)
		deriveDB = gdb
	} else {
		log.Printf("[epid] 派生写连接已启用 sql_log_bin=0（派生写不再进 binlog）")
	}
	cacheRdb, coordRdb, err := db.InitRedis(cfg.Redis)
	if err != nil {
		return nil, fmt.Errorf("init redis: %w", err)
	}
	// 离线 IP 归属地库(可选): 数据文件缺失/损坏时仅记录, 在线明细归属地列显示空, 不影响主流程。
	if err := geoip.Init("data/ip2region.db"); err != nil {
		log.Printf("[warn] geoip init: %v (在线明细 IP 归属地不可用)", err)
	}
	tokenMgr, err := auth.NewTokenManager(cfg.JWT.PrivateKey, cfg.JWT.PublicKey, cfg.JWT.TTL, cfg.JWT.Issuer)
	if err != nil {
		return nil, fmt.Errorf("init jwt: %w", err)
	}
	blob := blobstore.NewLocal(cfg.Blob.LocalDir, cfg.Blob.BaseURL)
	tx := repomysql.NewTxManager(gdb)

	// repositories
	movieRepo := repomysql.NewMovieRepository(gdb)
	searchRepo := repomysql.NewSearchRepository(gdb)
	// 启动一次性回填 name_pinyin(仅空值行), 让首字母搜索覆盖存量数据; 后台执行不阻塞启动。
	go func() {
		c, cancel := context.WithTimeout(context.Background(), 15*time.Minute)
		defer cancel()
		if n, err := repomysql.BackfillNamePinyin(c, gdb, 500); err != nil {
			log.Printf("[pinyin] backfill name_pinyin failed: %v", err)
		} else if n > 0 {
			log.Printf("[pinyin] backfilled name_pinyin for %d movie_search rows", n)
		}
	}()
	playRepo := repomysql.NewPlaySourceRepository(gdb)
	categoryRepo := repomysql.NewCategoryRepository(gdb)
	sourceRepo := repomysql.NewCollectSourceRepository(gdb)
	cronRepo := repomysql.NewCronTaskRepository(gdb)
	siteRepo := repomysql.NewSiteConfigRepository(gdb)
	versionRepo := repomysql.NewAppVersionRepository(gdb)
	fileRepo := repomysql.NewFileRepository(gdb)
	userRepo := repomysql.NewUserRepository(gdb)
	applyRepo := repomysql.NewRegisterApplyRepository(gdb)
	historyRepo := repomysql.NewHistoryRepository(gdb)
	favoriteRepo := repomysql.NewFavoriteRepository(gdb)
	skipRepo := repomysql.NewSkipSettingRepository(gdb)
	webSettingRepo := repomysql.NewWebSettingRepository(gdb)
	telemetryRepo := repomysql.NewTelemetryRepository(gdb)
	healthRepo := repomysql.NewSourceHealthRepository(gdb)
	speedSampleRepo := repomysql.NewSourceSpeedSampleRepository(gdb)
	failureRepo := repomysql.NewCollectFailureRepository(gdb)
	bannerRepo := repomysql.NewBannerRepository(gdb)

	// services
	filmSvc := service.NewFilmService(searchRepo, movieRepo, playRepo, categoryRepo, healthRepo, sourceRepo, cfg.PageSizes)
	userSvc := service.NewUserService(userRepo, historyRepo, favoriteRepo, skipRepo, searchRepo, tokenMgr, cfg.JWT.MaxDevices, cfg.JWT.TTL)
	userSvc.SetWebSettingRepo(webSettingRepo)
	configSvc := service.NewConfigService(siteRepo, versionRepo)
	// 登录策略(有效期/设备数)读 site_config(后台「系统设置 → 账号与安全」), 下次登录生效。
	userSvc.SetPolicyProvider(func(ctx context.Context) (time.Duration, int) {
		c, err := configSvc.SiteConfig(ctx)
		if err != nil || c == nil {
			return 0, 0
		}
		ttl, devices := c.AuthTokenTTLHours, c.MaxDeviceLogin
		if ttl <= 0 {
			ttl = service.DefaultAuthTokenTTLHours
		}
		if devices <= 0 {
			devices = service.DefaultMaxDeviceLogin
		}
		return time.Duration(ttl) * time.Hour, devices
	})
	// 自注册 + 邮件通道(注册模式/发码/open 注册/apply 申请审核; SMTP 凭据在 site_config 热生效)
	registerSvc := service.NewRegisterService(siteRepo, userRepo, applyRepo, tx, userSvc)
	// 登录即时反馈(仅 apply 模式): 账号不存在时按申请态返回"审核中/已驳回"
	userSvc.SetApplyLookup(registerSvc.ApplyFeedback)
	telemetrySvc := service.NewTelemetryService(telemetryRepo, searchRepo, favoriteRepo, nil, configSvc)
	// TMDB 客户端: key 只认后台(保存/清除即热替换, 无 env 兜底); 语言与反代地址是"基本不会改"的部署项。
	tmdbClient := tmdb.New("", cfg.TMDB.Lang, cfg.TMDB.APIBase, cfg.TMDB.ImageBase)
	manageSvc := service.NewManageService(sourceRepo, cronRepo, siteRepo, versionRepo, fileRepo, categoryRepo, searchRepo, movieRepo, playRepo, healthRepo, speedSampleRepo, tx, userSvc, blob, tmdbClient)
	engine := spider.NewEngine(movieRepo, searchRepo, playRepo, categoryRepo, fileRepo, tx, blob, failureRepo, service.DefaultSpiderMaxGoroutine)
	// 采集并发三个上限(总/主站/从站)读 site_config(后台「系统设置 → 采集性能」), 下一轮采集生效。
	engine.SetLimitsProvider(func() spider.Limits {
		def := spider.Limits{
			Max: service.DefaultSpiderMaxGoroutine, Master: service.DefaultSpiderMasterWorkers,
			Slave: service.DefaultSpiderSlaveWorkers,
		}
		c, err := configSvc.SiteConfig(context.Background())
		if err != nil || c == nil {
			return def
		}
		// 0/负值交给 spider.Limits.clamp 兜底, 这里只做搬运
		return spider.Limits{Max: c.SpiderMaxGoroutine, Master: c.SpiderMasterMaxWorkers, Slave: c.SpiderSlaveMaxWorkers}
	})
	taskRunRepo := repomysql.NewTaskRunRepository(gdb)
	taskSvc := service.NewTaskRunService(taskRunRepo)
	spiderSvc := service.NewSpiderService(engine, sourceRepo, cronRepo, healthRepo, failureRepo, taskSvc)
	// P1-1 / U1（2026-11-10）：装配 epid 派生服务 —— 采集任务收尾后由
	// `service.DeriveEpidInBackground()`（见 spider_service 的 cron 收尾）异步触发一轮派生。
	// 未装配 ⇒ 后台触发是 no-op（安全降级）。
	// T3（epid 源头校正层, 2026-11-12）：同时装配裁定台账 repo —— A 点（派生写库前套用校正）
	// 与 B/C 管理端入口都依赖它；未装配 ⇒ A 点跳过、B/C 报错（安全降级）。
	epidSvc := service.NewEpidService(repomysql.NewEpidRepositoryWithDeriveDB(gdb, deriveDB))
	epidSvc.SetEpidOverrideRepo(repomysql.NewEpidOverrideRepository(gdb))
	service.SetDefaultEpidService(epidSvc)
	// P1-1b（2026-11-10）：把"按 match_key 批量取 epid"装配进 service（详情/播放出参带 epid）；
	// 未装配 ⇒ 出参不带 epid ⇒ 端侧回退实时解析（安全降级）。
	repomysql.SetDefaultEpidRepo(repomysql.NewEpidRepositoryWithDeriveDB(gdb, deriveDB))
	service.SetEpidLookup(repomysql.LookupEpidsByMatchKeys)
	bannerSvc := service.NewBannerService(bannerRepo, filmSvc)

	// TMDB 横图回填 worker: 每轮解析 key(后台 DB > env), 未配置时轻量探测后静默等待。
	backdropSvc := service.NewBackdropService(movieRepo, searchRepo, bannerSvc, blob, tmdbClient, siteRepo)
	// 年份脏值异步核实 worker（越界年份逐条到 TMDB 核实；无 key 时整体 no-op）
	yearVerifySvc := service.NewYearVerifyService(movieRepo, tmdbClient)
	// 事件挂钩: 采集落库/轮播变更/后台改 key → 立即触发横图重算(20min 兜底扫描之外的主路径)。
	spiderSvc.OnSettled = backdropSvc.Kick
	bannerSvc.OnChange = backdropSvc.Kick
	manageSvc.OnTMDBKeyChange = backdropSvc.Kick

	// 榜单热度刷新: 每日 04:00 拉豆瓣 L1 榜单(8 集合 / 约 675 条 / 18 次请求),
	// 匹配本地影片后写 hot_rank / hot_rank_at / hot_score, 顺带回填 db_id 与 db_score。
	hotSvc := service.NewHotService(movieRepo, searchRepo, douban.New())
	// 弹幕服务(聚合链路: danmu_api dandanplay v2; 旧 vendors/分段链路已下线 2026-10-31。
	// siteRepo 注入后台配置: danmu_enabled 总开关, 直读库现值)。
	danmuSvc := service.NewDanmuService(movieRepo, danmu.NewDandan(cfg.Danmu.APIURL, cfg.Danmu.APIToken), siteRepo)
	liveSvc := service.NewLiveService(repomysql.NewLiveSourceRepository(gdb), repomysql.NewLiveChannelStateRepository(gdb), live.NewClient())
	// 源没配 epg_url 时回落到系统默认节目单（可用 LIVE_EPG_DEFAULT_URL 覆盖/关闭）
	liveSvc.ApplyEPGDefaultURLFromEnv()

	// 统一任务中心（只读目录）：内置任务注册表 + cron 动态展开
	taskSettingRepo := repomysql.NewTaskSettingRepo(gdb)
	taskCenterSvc := service.NewTaskCenterService(filmSvc, cronRepo, taskRunRepo, taskSettingRepo, sourceRepo,
		spiderSvc, hotSvc, backdropSvc, manageSvc, yearVerifySvc,
		// 运行时策略可配（TASK_RETENTION_DAYS / TASK_TICK_SECONDS），此前是写死的 30 天 / 30s
		service.TaskCenterOptions{
			RetentionDays: cfg.Tasks.RetentionDays,
			TickEvery:     cfg.Tasks.TickEvery,
			Ledger:        taskSvc, // 台账写入口与采集任务共用同一条实现
		})

	// 直播域内置任务（EPG 刷新，默认停用）挂进任务中心
	taskCenterSvc.AttachLive(liveSvc)

	handlers := &handler.Handlers{
		Film: filmSvc, User: userSvc, Config: configSvc,
		Telemetry: telemetrySvc, Manage: manageSvc, Spider: spiderSvc, Banner: bannerSvc,
		Backdrop:   backdropSvc,
		Hot:        hotSvc,
		Tasks:      taskSvc,
		TaskCenter: taskCenterSvc,
		Online:     service.NewOnlineService(cacheRdb),
		Register:   registerSvc,
		Danmu:      danmuSvc, Live: liveSvc,
		Blob: blob, ResetToken: cfg.Spider.ResetToken,
	}

	return &App{
		gdb: gdb, cacheRdb: cacheRdb, coordRdb: coordRdb,
		userSvc: userSvc, spiderSvc: spiderSvc, backdropSvc: backdropSvc, hotSvc: hotSvc, yearVerifySvc: yearVerifySvc, filmSvc: filmSvc,
		// ⚠️ 这个字段漏赋值过一次（2026-11-26 发版 panic）：main 里 app.taskCenter.NormalizeCronSchedules(rootCtx)
		// 与 NewTaskScheduler(app.taskCenter) 都会用到它，nil 时第一个启动调用就空指针。新增 App 字段时务必回填。
		taskCenter: taskCenterSvc,
		handlers:   handlers,
	}, nil
}

// health 就绪探针: ping mysql + redis(cache/coord)。
func (a *App) health(c *gin.Context) {
	ctx, cancel := context.WithTimeout(c.Request.Context(), 2*time.Second)
	defer cancel()
	if sqlDB, err := a.gdb.DB(); err != nil || sqlDB.PingContext(ctx) != nil {
		c.String(http.StatusServiceUnavailable, "mysql down")
		return
	}
	if a.cacheRdb.Ping(ctx).Err() != nil || a.coordRdb.Ping(ctx).Err() != nil {
		c.String(http.StatusServiceUnavailable, "redis down")
		return
	}
	c.String(http.StatusOK, "ok")
}

func runHealthcheck() int {
	port := os.Getenv("SERVER_PORT")
	if port == "" {
		port = "3601"
	}
	client := &http.Client{Timeout: 3 * time.Second}
	resp, err := client.Get("http://127.0.0.1:" + port + "/healthz")
	if err != nil {
		fmt.Fprintf(os.Stderr, "healthcheck: %v\n", err)
		return 1
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 1
	}
	return 0
}
