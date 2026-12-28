// Package router 装配 /api/v1 路由表。
package router

import (
	"github.com/gin-gonic/gin"

	"server/internal/config"
	"server/internal/handler"
	"server/internal/middleware"
	"server/internal/service"
)

// Register 在 engine 上挂载全部 /api/v1 业务路由(健康检查由调用方单独注册)。
func Register(r *gin.Engine, h *handler.Handlers, us *service.UserService, cfg *config.Config) {
	r.Use(middleware.Recovery(), middleware.Trace(), middleware.Cors(cfg.CORS))

	v1 := r.Group("/api/v1")

	// ---- 公开内容 (GET 可边缘缓存) ----
	v1.GET("/home", h.Home)
	v1.GET("/categories", h.Categories)
	v1.GET("/categories/:pid/filters", h.Filters)
	v1.GET("/films", h.Films)
	v1.GET("/films/classify", h.Classify)
	// 演员影片列表(静态段; 与下方 /films/:mid 参数段共存, gin v1.6+ 支持且静态优先匹配)。
	// 限流(2026-11-07 审查): 每请求一次 movie 全表 LIKE 扫描, 随机 name 在 nginx 缓存全 miss。
	v1.GET("/films/by-actor", middleware.RateLimit("actor", 30, 10), h.ActorFilms)
	v1.GET("/films/by-actor/facets", middleware.RateLimit("actor", 30, 10), h.ActorFacets)
	v1.GET("/hotboard", h.HotBoard)
	v1.GET("/hotboard/filters", h.HotBoardFilters)
	v1.GET("/films/:mid", h.Detail)
	v1.GET("/films/:mid/play", h.Play)
	v1.GET("/films/:mid/related", h.Related)
	// 弹幕: 来源候选(低频, 轻限流) + B站弹幕代理(公开无鉴权, 评审 7.2 必须限流)。
	// 聚合弹幕(按标题匹配, 公开无鉴权必须限流): 静态段, 与下方 :provider 参数段共存。
	v1.GET("/danmu/aggregate", middleware.RateLimit("danmu", 30, 10), h.DanmuAggregate)
	// 路径 B 分段点播（腾讯等）：episodes 分集匹配 / segments 分段索引 / comments 单段弹幕。
	// 前端按 currentTime 预拉（当前段+后续 2 段），单请求 3s 超时（service segHC）。
	// :provider 参数化（入口统一走 service.validatePathBProvider 白名单校验，未启用 → 400）；
	// 直播: 源列表(轻) + 频道解析(服务端拉 m3u + 缓存, 公开无鉴权必须限流)。
	v1.GET("/live/sources", middleware.RateLimit("live", 60, 30), h.LiveSources)
	v1.GET("/live/sources/:id/channels", middleware.RateLimit("live", 30, 30), h.LiveChannels)
	v1.GET("/live/sources/:id/epg", middleware.RateLimit("live", 30, 30), h.LiveEPG)
	v1.GET("/live/sources/:id/epg/now", middleware.RateLimit("live", 30, 30), h.LiveEPGNow)
	// 咪咕签名：config 下发给安卓本地签名（方案 C）；sign 为服务端参考实现（校验/自测用）。
	v1.GET("/live/migu/sign", middleware.RateLimit("live", 120, 30), h.MiguSign)
	v1.GET("/live/migu/sign-config", middleware.RateLimit("live", 120, 30), h.MiguSignConfig)
	v1.GET("/config/site", h.SiteConfig)
	v1.GET("/banners", h.HomeBanners)
	// APK 版本协商：可选鉴权 —— 带了有效 token 才可能命中灰度白名单，没带照常返回稳定版。
	v1.GET("/app/version/latest", middleware.OptionalAuthToken(us), h.VersionLatest)
	v1.POST("/telemetry/events", middleware.RateLimit("telemetry", 60, 20), h.TelemetryIngest)
	// 采集源测速样本上报(公开, 限流): 安卓播放器每轮源测速一批 → 采集源管理页 P90 延时。
	v1.POST("/source-speed/samples", middleware.RateLimit("srcspeed", 60, 20), h.SourceSpeedReport)
	// 在线心跳上报(公开, 限流): 播放器/页面每 30s 上报一次 {sid, watching}, 供后台在线统计。
	v1.POST("/online/heartbeat", middleware.RateLimit("onlinehb", 60, 30), h.OnlineHeartbeat)

	// ---- 认证 ----
	v1.POST("/auth/login", middleware.RateLimit("login", 10, 0.5), h.Login)
	// 扫码登录(设备码流程): 发码 / 轮询 公开, 确认(confirm)需登录(在 me 组内)
	v1.POST("/auth/device/code", middleware.RateLimit("devcode", 10, 0.5), h.DeviceCode)
	v1.POST("/auth/device/poll", middleware.RateLimit("devpoll", 120, 5), h.DevicePoll)
	// 账号自注册(公开): register_mode=off 时入口关闭; open 自由注册 / apply 申请审核(P2)。
	// IP 桶之外, 邮箱级频率(1 分钟 1 封 + 日 5 封)与全局日配额在 RegisterService 内控。
	v1.GET("/auth/register-config", h.RegisterConfig)
	v1.GET("/auth/register/check-username", middleware.RateLimit("regnamecheck", 60, 1), h.CheckUserName)
	v1.POST("/auth/register/code", middleware.RateLimit("regcode", 10, 0.05), h.SendRegisterCode)
	v1.POST("/auth/register", middleware.RateLimit("register", 10, 0.05), h.RegisterAccount)
	// 申请制(apply): 提交申请 / 进度查询 / 激活邮件重发 / 激活设密自动登录。
	v1.POST("/auth/register/apply", middleware.RateLimit("apply", 10, 0.05), h.RegisterApply)
	v1.GET("/auth/apply/status", middleware.RateLimit("applystatus", 30, 0.2), h.ApplyStatus)
	v1.POST("/auth/apply/resend", middleware.RateLimit("applyresend", 10, 0.05), h.ApplyResend)
	v1.POST("/auth/activate", middleware.RateLimit("activate", 10, 0.05), h.Activate)
	v1.POST("/auth/password/reset-link", middleware.RateLimit("resetlink", 10, 0.05), h.RequestPwdReset)
	v1.POST("/auth/password/reset", middleware.RateLimit("resetpwd", 10, 0.05), h.ResetPwd)

	// ---- 用户(Bearer + no-store) ----
	me := v1.Group("")
	me.Use(middleware.AuthToken(us), middleware.NoStore())
	{
		me.POST("/auth/logout", h.Logout)
		me.POST("/auth/device/confirm", h.DeviceConfirm)
		me.GET("/me", h.UserInfo)
		me.PATCH("/me/password", h.ChangePassword)
		me.GET("/me/histories", h.HistoryList)
		me.POST("/me/histories", h.HistoryUpsert)
		me.DELETE("/me/histories", h.HistoryDelete)
		me.DELETE("/me/histories/clear", h.HistoryClear)
		me.GET("/me/favorites", h.FavoriteList)
		me.POST("/me/favorites", h.FavoriteAdd)
		me.DELETE("/me/favorites", h.FavoriteRemove)
		me.GET("/me/favorites/:mid", h.FavoriteCheck)
		// 账号级片头/片尾跳过设置(跨设备)
		me.GET("/me/skip-settings", h.SkipList)
		me.PUT("/me/skip-settings/:mid", h.SkipSave)
		me.DELETE("/me/skip-settings/:mid", h.SkipReset)
		// 账号级 Web 设置快照(弹幕开关/弹幕配置/广告过滤/连播等, JSON blob 整存整取)
		me.GET("/me/web-settings", h.WebSettingGet)
		me.PUT("/me/web-settings", h.WebSettingPut)
	}

	// ---- 维护窗口（部署/迁移/备份 agent 调用；X-Maint-Token，不需要管理员 JWT）----
	// 单独成组而不是挂在 mg 下: 调它的是服务器上的部署脚本/agent，没有用户会话；
	// 只开放"暂停/恢复/查状态"三个运维动作，令牌未配置时整组拒绝（fail-closed）。
	maint := v1.Group("/manage/task-center")
	maint.Use(middleware.MaintToken(cfg.MaintToken), middleware.NoStore())
	{
		maint.POST("/pause", h.TaskCenterPauseAll)
		maint.POST("/resume", h.TaskCenterResumeAll)
		maint.GET("/control", h.TaskCenterControl)
	}

	// ---- 管理后台(Bearer + Admin + no-store) ----
	mg := v1.Group("/manage")
	mg.Use(middleware.AuthToken(us), middleware.RequireAdmin(), middleware.NoStore())
	{
		mg.GET("/dashboard", h.Dashboard)
		mg.GET("/dashboard/trends", h.DashboardTrends)          // 仪表盘按天趋势 + sparkline/delta 数据源(?days=7)
		mg.GET("/online/overview", h.OnlineOverview)            // 当前在线人数 / 观看中人数(内存, 实时)
		mg.GET("/online/daily-sessions", h.OnlineDailySessions) // 今日/近7天访问用户明细(?days=1|7)
		mg.GET("/site-config", h.GetSiteConfig)
		mg.POST("/site-config", h.SaveSiteConfig)
		// 壳灰度策略（M4）: 读/写独立端点，不随站点信息表单走
		mg.GET("/shell-policy", h.GetShellPolicy)
		mg.PUT("/shell-policy", h.SaveShellPolicy)
		mg.POST("/tmdb-key", h.SetTMDBKey)
		mg.DELETE("/tmdb-key", h.ClearTMDBKey)
		// 邮件通道与注册模式: 凭据掩码读 / 独立写 / 未保存表单值测试发送(错误原文回显)。
		mg.GET("/mail/config", h.GetMailConfig)
		mg.PUT("/mail/config", h.SaveMailConfig)
		// 弹幕服务后台配置: 总开关 + 开放平台白名单(独立 DTO 端点, 仿 mail/config 范式)。
		mg.GET("/danmu-config", h.GetDanmuConfig)
		mg.PUT("/danmu-config", h.SaveDanmuConfig)
		mg.POST("/mail/test", h.TestMail)
		// 直播源管理: 列表/新增/改/删（改删清该源频道缓存, 见 LiveService）。
		mg.GET("/live-sources", h.ListLiveSources)
		mg.POST("/live-sources", h.CreateLiveSource)
		// 重排必须在 :id 之前注册，且用独立字面量段 reorder（不与 :id 同位置冲突）
		mg.POST("/live-sources/reorder", h.ReorderLiveSources)
		mg.PUT("/live-sources/:id", h.UpdateLiveSource)
		mg.DELETE("/live-sources/:id", h.DeleteLiveSource)
		mg.POST("/live-sources/:id/health/reset", h.ResetLiveSourceHealth)
		// 端侧探测结果上报：写 Redis 健康缓存（探源已端侧化，结果需持久化）
		mg.POST("/live-sources/:id/health", h.ReportLiveChannelHealth)
		// 直播顶栏入口开关(web/TV 顶栏是否显示"直播"; 侧边栏固定显示不消费此列)。
		mg.GET("/live-nav", h.GetLiveNav)
		mg.PUT("/live-nav", h.SaveLiveNav)
		// 直播频道管理: 覆盖层(隐藏/改名/自定义频道增删改)。
		// 探源改为端侧执行(服务器无 IPv6 出口, 服务端探测误伤 IPv6-only 源)。
		mg.GET("/live-channels", h.ListLiveChannelsManage)
		mg.PUT("/live-channels", h.UpsertLiveChannel)
		mg.POST("/live-channels/hide-batch", h.SetLiveChannelsHidden)
		mg.POST("/live-sources/:id/refresh", h.RefreshLiveSourceChannels)
		mg.DELETE("/live-channels", h.DeleteLiveChannel)
		// 运行参数(后台「系统设置」): 登录有效期 / 设备数 / 采集并发 —— 都存 site_config, 保存即改。
		mg.GET("/settings", h.GetRuntimeSettings)
		mg.PUT("/settings", h.SaveRuntimeSettings)
		// 在线会话: 查看当前生效的登录凭据(用户/IP/UA/登录时间/最近活跃) + 踢单设备下线。
		mg.GET("/sessions", h.ManageSessions)
		mg.DELETE("/sessions/:id", h.ManageRevokeSession)
		// 注册审核(apply 模式): 列表 / 通过(发激活邮件) / 驳回(必填理由) / 激活邮件补发。
		mg.GET("/register/applies", h.ManageApplies)
		mg.POST("/register/applies/:id/approve", h.ManageApprove)
		mg.POST("/register/applies/:id/reject", h.ManageReject)
		mg.POST("/register/applies/:id/resend-activation", h.ManageResendActivation)
		// 榜单热度: 手动跑一轮豆瓣榜单刷新(每日 04:00 自动跑, 这里是排障/补跑入口)。
		mg.POST("/hot/refresh", h.HotRefresh)
		// TMDB 横图: 手动触发单片回填(轮播管理页「获取横图」)。
		mg.POST("/backdrop/fill", h.BackdropFill)
		mg.GET("/films/:mid/tmdb/candidates", h.BackdropCandidates) // 横图候选列表(先看条目再选)
		// 轮播屏蔽: 幂等禁用影片自动补位(候选位「禁用」按钮)。
		mg.POST("/banners/disable", h.DisableBannerByMid)
		// 用户管理: 列表(用户名搜索, /users 已有) / 新增(POST /users 已有) / 编辑(用户名+角色) / 删除 / 禁用启用(踢下线) / 重置密码(踢下线)。
		mg.PUT("/users/:id", h.ManageUserUpdate)
		mg.DELETE("/users/:id", h.ManageUserDelete)
		mg.PATCH("/users/:id/disabled", h.ManageUserSetDisabled)
		mg.PATCH("/users/:id/password", h.ManageUserResetPassword)

		mg.GET("/collect-sources", h.ListSources)
		mg.POST("/collect-sources", h.UpsertSource)
		mg.GET("/collect-sources/health", h.ListSourceHealth) // 健康度面板(静态段, 先于 :id)
		mg.POST("/collect-sources/test", h.TestAllSources)    // 全量测速(静态段, 先于 :id 注册)
		mg.GET("/collect-sources/:id", h.GetSource)
		mg.PUT("/collect-sources/:id", h.UpsertSource)
		mg.DELETE("/collect-sources/:id", h.DeleteSource)
		mg.POST("/collect-sources/:id/test", h.TestSource)
		// 端侧播放测速: 取样本 m3u8 / 回传浏览器端实测延时。
		mg.GET("/collect-sources/:id/sample-m3u8", h.SourceSampleM3u8)
		mg.POST("/collect-sources/:id/play-latency", h.RecordPlayLatency)

		mg.GET("/cron-tasks", h.ListCrons)
		mg.POST("/cron-tasks", h.UpsertCron)
		mg.PUT("/cron-tasks/:id", h.UpsertCron)
		mg.DELETE("/cron-tasks/:id", h.DeleteCron)
		// 定时任务"立即执行"一次(不改变调度表, 登记为手动任务)。
		mg.POST("/cron-tasks/:id/run", h.CronRun)

		// 任务管理: 运行台账(全部定时/手动任务的历史、状态、失败原因与重跑)。
		// 静态段先于 :id 注册。
		mg.GET("/task-center/tasks", h.TaskCenterTasks) // 统一任务中心（只读）
		mg.GET("/task-center/overview", h.TaskCenterOverview)
		mg.POST("/task-center/tasks/batch-state", h.TaskCenterBatchState) // 批量启用/停用
		mg.GET("/task-center/schedule", h.TaskCenterSchedule)             // 调度态只读诊断
		mg.GET("/task-center/runs/pending", h.TaskCenterPendingRuns)      // 待处理异常（已重跑成功的不再出现）
		mg.PUT("/task-center/tasks/:key/setting", h.TaskCenterUpdateSetting)
		mg.POST("/task-center/tasks/:key/run", h.TaskCenterRun)
		mg.POST("/task-center/tasks/:key/pause", h.TaskCenterPause)
		mg.POST("/task-center/tasks/:key/resume", h.TaskCenterResume)
		mg.POST("/task-center/tasks/:key/stop", h.TaskCenterStop)
		mg.POST("/task-center/runs/:id/rerun", h.TaskCenterRerun)      // 异常：重新执行
		mg.POST("/task-center/runs/:id/ignore", h.TaskCenterIgnoreRun) // 异常：忽略/恢复
		mg.GET("/tasks/runs", h.TaskRuns)
		mg.GET("/tasks/overview", h.TaskOverview)
		mg.POST("/tasks/:id/rerun", h.TaskRerun)

		mg.GET("/categories", h.ListCategories)
		mg.POST("/categories", h.UpsertCategory)
		mg.PUT("/categories/:id", h.UpsertCategory)
		mg.DELETE("/categories/:id", h.DeleteCategory)

		mg.GET("/files", h.ListFiles)
		mg.POST("/files", h.UploadFile)
		mg.DELETE("/files/:id", h.DeleteFile)

		mg.GET("/app-versions", h.ListVersions)
		mg.POST("/app-versions", h.CreateVersion)
		// 已发布的版本不允许删除（2026-12-28）：只有 生效/失效 与 改更新说明 两个操作
		mg.PUT("/app-versions/:id/active", h.SetVersionActive)
		mg.PATCH("/app-versions/:id", h.UpdateVersion)
		mg.POST("/app-versions/apk", h.UploadApk)

		mg.GET("/banners/effective", h.BoardBanners)
		mg.POST("/banners/move", h.MoveBanner)
		mg.POST("/banners", h.UpsertBanner)
		mg.PUT("/banners/:id", h.UpsertBanner)
		mg.DELETE("/banners/:id", h.DeleteBanner)

		mg.GET("/users", h.ListUsers)
		mg.POST("/users", h.CreateUser)

		mg.GET("/films", h.ManageFilms)
		mg.POST("/films", h.AddFilm)
		mg.POST("/douban/score-backfill/run", h.DoubanScoreBackfill) // 欠账补查（手动，默认不启用定时）
		mg.GET("/douban/score-backfill/progress", h.DoubanScoreBackfillProgress)
		mg.POST("/douban/batch/pause", h.DoubanBatchPause)              // 暂停（可继续）
		mg.POST("/douban/batch/resume", h.DoubanBatchResume)            // 继续
		mg.POST("/douban/batch/stop", h.DoubanBatchStop)                // 中止（不可续）
		mg.GET("/films/:mid/douban/candidates", h.FilmDoubanCandidates) // 豆瓣候选（可改片名）
		mg.POST("/films/:mid/douban", h.FilmDoubanRefresh)              // 取豆瓣 ID/评分（可指定候选）
		mg.GET("/films/:mid", h.ManageGetFilm)
		mg.GET("/films/:mid/detail", h.ManageFilmDetail)                     // 影片 + 全部源与集(实时)
		mg.DELETE("/films/:mid/sources/:rowId", h.ManageDeleteFilmSourceRow) // 删重复源行(仅冗余行)
		mg.DELETE("/films/:mid", h.DeleteFilm)                               // 软删(可在回收站恢复)
		mg.POST("/films/:mid/restore", h.RestoreFilm)                        // 从回收站恢复

		mg.GET("/spider/jobs", h.SpiderJobs)
		mg.POST("/spider/jobs", h.SpiderStart)
		mg.POST("/spider/jobs/:id/pause", h.SpiderPause)
		mg.POST("/spider/jobs/:id/resume", h.SpiderResume)
		mg.POST("/spider/jobs/:id/cancel", h.SpiderCancel)
		mg.POST("/spider/reset", h.SpiderReset)
		mg.POST("/spider/category-cover", h.CategoryCover)
		mg.POST("/spider/search", h.SpiderSearch)      // 按片名搜索各源(预览, 不落库)
		mg.POST("/spider/collect-film", h.CollectFilm) // 按片名采集(单/多/全部源)
		mg.POST("/spider/collect-ids", h.CollectIds)   // 按上游 vod id **批量**补采(000052 定向补采通道)
		// epid 派生运维（H2, 2026-11-11）：一键全量派生（mode=fill 补缺 / rebuild 清空重建）+ 只读验收报告
		mg.POST("/epid/derive-all", h.ManageEpidDeriveAll)
		mg.GET("/epid/report", h.ManageEpidReport)
		// 容忍口径（M4，2026-11-16）：按需计算（不进 600s 快照），用于评估"错位治好后能收编多少片"。
		mg.GET("/epid/alignment/tolerant", h.ManageEpidAlignmentTolerant)
		// 日期对齐口径（S，2026-11-17）：同样按需计算；只供指标层，读侧不消费
		mg.GET("/epid/alignment/date", h.ManageEpidAlignmentDate)
		// 对齐率分层漏斗（L0~L6，2026-11-18）：读快照（重算走下方 POST /refresh 后台单飞，P11）；只做判定不改 epid
		mg.GET("/epid/alignment/funnel", h.ManageEpidAlignmentFunnel)
		// 漏斗快照异步刷新（P11）：现算 ~9min，故改为后台任务 + 读快照
		mg.POST("/epid/alignment/funnel/refresh", h.ManageEpidAlignmentFunnelRefresh)
		// epid 源头校正层（第②段 T4, 2026-11-12）：裁定台账管理面。
		// import/GET 不受 D3 生效开关影响（先录入核对）；apply/recompute 受开关把守（默认关 ⇒ 403）；
		// PUT /enabled 是开关本体（内存态，重启回默认关 = fail-safe）。红线③：出参全为计数/白名单视图。
		mg.POST("/epid/overrides/import", h.ManageEpidOverrideImport)
		mg.POST("/epid/overrides/apply", h.ManageEpidOverrideApply)
		mg.POST("/epid/overrides/recompute", h.ManageEpidOverrideRecompute)
		mg.GET("/epid/overrides", h.ManageEpidOverrideList)
		mg.PUT("/epid/overrides/enabled", h.ManageEpidOverrideSetEnabled)

		// 采集失败台账: 页级失败补采(列表 / 触发补采 / 清理已处理)。
		// 静态段须先于任何 :id 段注册。
		mg.GET("/collect-failures", h.ListCollectFailures)
		mg.POST("/collect-failures/recover", h.RecoverCollectFailures)
		mg.DELETE("/collect-failures/handled", h.ClearHandledFailures)
		mg.DELETE("/spider/sources/:id/data", h.DeleteSourceData)
		mg.GET("/spider/sources/:id/purge-progress", h.SourcePurgeProgress)
		// 域名替换工具（macrep）：拉取只写规则表；预览只读；执行动作另行加入
		mg.POST("/domain-replace/fetch", h.DomainReplaceFetch)
		mg.GET("/domain-replace/sources", h.DomainReplaceSources) // 支持的公告来源清单
		mg.GET("/domain-replace/rules", h.DomainReplaceRules)
		mg.POST("/domain-replace/rules", h.DomainReplaceCreate)    // 手工录入规则
		mg.PUT("/domain-replace/rules/:id", h.DomainReplaceUpdate) // 手工编辑单条规则
		mg.GET("/domain-replace/rules/:id/preview", h.DomainReplacePreview)
		mg.POST("/domain-replace/rules/:id/state", h.DomainReplaceSetState)
		mg.POST("/domain-replace/rules/:id/apply", h.DomainReplaceApply)      // 异步执行，返回 started
		mg.GET("/domain-replace/rules/:id/progress", h.DomainReplaceProgress) // 执行进度 // 按源清空 movie_play_source（需 confirm=id）

		mg.GET("/telemetry/overview", h.TelemetryOverview)
		mg.GET("/telemetry/events", h.TelemetryEvents)
		mg.GET("/telemetry/top-paths", h.TelemetryTopPaths)
		mg.GET("/telemetry/api-perf", h.TelemetryApiPerf)
		mg.GET("/telemetry/hot-films", h.TelemetryHotFilms)
		mg.GET("/telemetry/most-favorited", h.TelemetryMostFavorited)
		mg.POST("/telemetry/resolve", h.TelemetryResolve)
		mg.POST("/telemetry/unresolve", h.TelemetryUnresolve)
		mg.POST("/telemetry/purge-bots", h.TelemetryPurge)                      // 清理历史脏数据(bot/扫描噪声)
		mg.POST("/telemetry/purge-api-errors", h.TelemetryPurgeApiErrors)       // 清理误记的 API HTTP 错误历史(api-4xx/5xx)
		mg.POST("/telemetry/purge-errors-before", h.TelemetryPurgeErrorsBefore) // 按龄清理错误(默认删5天前)
		mg.POST("/telemetry/purge-chunk-noise", h.TelemetryPurgeChunkNoise)     // 清理 chunk 加载失败噪声(部署自愈现象)
	}
}
