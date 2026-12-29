package entity

import (
	"gorm.io/gorm"

	"server/internal/bloburl"
)

// 采集源等级
const (
	GradeMaster int8 = 0 // 主站
	GradeSlave  int8 = 1 // 附属
)

// 采集源返回类型
const (
	ResultJSON int8 = 0
	ResultXML  int8 = 1
)

// 启用状态 (沿用旧语义: 0 启用 / 1 停用)
const (
	StateEnabled  int8 = 0
	StateDisabled int8 = 1
)

// CollectSource 采集源 (table: collect_source) — id 为站点字符串标识。
type CollectSource struct {
	Id   string `gorm:"column:id;primaryKey" json:"id"`
	Name string `gorm:"column:name" json:"name"`
	Uri  string `gorm:"column:uri" json:"uri"`
	// SiteUrl 站点网址(可选, 仅后台展示/点名称跳转用), 空 = 未填。
	SiteUrl string `gorm:"column:site_url" json:"siteUrl"`
	// Label 标签（2026-12-29）: 该源线路的说明标签, 如「高清」「播放快/高清」「香港加速」「720P」。
	// 后台可编辑; 公开接口 sources[].label 下发, 供 web / 安卓在源列表展示。
	Label        string `gorm:"column:label" json:"label"`
	ResultModel  int8   `gorm:"column:result_model" json:"resultModel"`
	Grade        int8   `gorm:"column:grade" json:"grade"`
	SyncPictures bool   `gorm:"column:sync_pictures" json:"syncPictures"`
	CollectType  int    `gorm:"column:collect_type" json:"collectType"`
	GradeScore   int    `gorm:"column:grade_score" json:"gradeScore"`
	IntervalMs   int    `gorm:"column:interval_ms" json:"intervalMs"`
	State        int8   `gorm:"column:state" json:"state"`
	CreatedAt    int64  `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
	UpdatedAt    int64  `gorm:"column:updated_at;autoUpdateTime:milli" json:"updatedAt"`
}

func (CollectSource) TableName() string { return "collect_source" }

// CronTask 采集定时任务 (table: cron_task)。
type CronTask struct {
	Id        int64       `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	SourceIds StringSlice `gorm:"column:source_ids;type:json" json:"sourceIds"`
	Spec      string      `gorm:"column:spec" json:"spec"` // 旧 cron 表达式（保留兼容，不再用于调度）
	// Schedule 友好文本周期（统一时间语义，由任务中心调度）：every:30m / daily:03:00 / weekly:1 03:00
	Schedule  string `gorm:"column:schedule" json:"schedule"`
	Time      int    `gorm:"column:time" json:"time"`
	Model     int8   `gorm:"column:model" json:"model"` // 见 CronModel* 常量: 0 自动全站 / 1 指定源 / 2 补采失败页
	State     int8   `gorm:"column:state" json:"state"`
	Remark    string `gorm:"column:remark" json:"remark"`
	EntryId   int    `gorm:"column:entry_id" json:"entryId"`
	LastRunAt int64  `gorm:"column:last_run_at" json:"lastRunAt"`
	CreatedAt int64  `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
	UpdatedAt int64  `gorm:"column:updated_at;autoUpdateTime:milli" json:"updatedAt"`
}

func (CronTask) TableName() string { return "cron_task" }

// cron_task.model 取值
const (
	CronModelAutoAll int8 = 0 // 自动采集全部启用源
	CronModelSomeSrc int8 = 1 // 只采 source_ids 指定的源
	CronModelRecover int8 = 2 // 按失败台账补采失败页
)

// 采集失败台账状态
const (
	FailurePending   int8 = 0  // 待补采
	FailureHandled   int8 = 1  // 已处理
	FailureStatusAny int8 = -1 // 查询用: 不限状态
)

// CollectFailure 采集页级失败台账 (table: collect_failure)。
// 记下"哪个源、哪一页、什么参数"失败, 使失败页可被补采 —— 否则失败页的内容永久丢失。
type CollectFailure struct {
	Id        int64  `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	SourceId  string `gorm:"column:source_id" json:"sourceId"`
	PageNo    int    `gorm:"column:page_no" json:"pageNo"`
	Hours     int    `gorm:"column:hours" json:"hours"` // 0=全量, >0 为增量小时
	Cause     string `gorm:"column:cause" json:"cause"`
	Status    int8   `gorm:"column:status" json:"status"`
	Attempts  int    `gorm:"column:attempts" json:"attempts"`
	CreatedAt int64  `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
	UpdatedAt int64  `gorm:"column:updated_at;autoUpdateTime:milli" json:"updatedAt"`
}

func (CollectFailure) TableName() string { return "collect_failure" }

// 采集源健康状态
const (
	HealthUnknown  = "unknown"
	HealthHealthy  = "healthy"
	HealthDegraded = "degraded"
	HealthDown     = "down"
)

// SourceHealth 采集源健康度 (table: source_health) — 一源一行最新快照 + 连续失败计数。
// suppressed=true 表示连续失败达阈值被自动停采(与 CollectSource.State 正交, 不互相覆盖)。
// 测速拆两类: 采集(服务端打采集 API) 与 播放(浏览器端直连 CDN), 各记延时 + 检测时间;
// SampleM3u8/PlayLatencyMs 为服务端抽样 m3u8 的产物, 延时供播放线路排序。
type SourceHealth struct {
	SourceId         string `gorm:"column:source_id;primaryKey" json:"sourceId"`
	Status           string `gorm:"column:status" json:"status"`
	ConsecutiveFails int    `gorm:"column:consecutive_fails" json:"consecutiveFails"`
	Suppressed       bool   `gorm:"column:suppressed" json:"suppressed"`
	LastOk           bool   `gorm:"column:last_ok" json:"lastOk"`
	LatencyMs        int64  `gorm:"column:latency_ms" json:"latencyMs"`
	BestMs           int64  `gorm:"column:best_ms" json:"bestMs"`
	Films            int    `gorm:"column:films" json:"films"`
	PageCount        int    `gorm:"column:page_count" json:"pageCount"`          // 分页总数(资源最全判定)
	Total            int    `gorm:"column:total" json:"total"`                   // 目录总片数
	PlayLatencyMs    int64  `gorm:"column:play_latency_ms" json:"playLatencyMs"` // 服务端抽样 m3u8 延时(0=未测), 供播放线路排序
	OkCount          int    `gorm:"column:ok_count" json:"okCount"`
	Probes           int    `gorm:"column:probes" json:"probes"`
	Message          string `gorm:"column:message" json:"message"`
	CheckedAt        int64  `gorm:"column:checked_at" json:"checkedAt"`
	ApiCheckedAt     int64  `gorm:"column:api_checked_at" json:"apiCheckedAt"`     // 采集速度(服务端 API)检测时间(ms)
	PlayCheckedAt    int64  `gorm:"column:play_checked_at" json:"playCheckedAt"`   // 播放速度(浏览器端)检测时间(ms)
	SampleM3u8       string `gorm:"column:sample_m3u8" json:"sampleM3u8"`          // 最近探测解析到的样本 m3u8(端侧播放测速用)
	PlayLatencyWeb   int64  `gorm:"column:play_latency_web" json:"playLatencyWeb"` // 浏览器端测播放: 每 5 秒内容下载耗时 ms(2026-12-28 口径; 0=未测)
	UpdatedAt        int64  `gorm:"column:updated_at" json:"updatedAt"`
}

func (SourceHealth) TableName() string { return "source_health" }

// SourceSpeedSample 采集源测速样本 (table: source_speed_sample) — 每次测速一条, 滚动保留 30 天。
// Kind: api=服务端测采集 / play=浏览器端测播放 / app=安卓播放器源测速。
// 用途: 每源测速 P90(采集源管理页标记/档位); 旧样本由健康巡检验时清理。
// 口径: play/app 自 2026-12-28 起为「每 5 秒内容下载耗时 ms」(api 仍为采集接口延时, 不入 P90 口径)。
type SourceSpeedSample struct {
	Id        int64  `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	SourceId  string `gorm:"column:source_id" json:"sourceId"`
	Kind      string `gorm:"column:kind" json:"kind"`
	Ok        bool   `gorm:"column:ok" json:"ok"`
	LatencyMs int64  `gorm:"column:latency_ms" json:"latencyMs"`
	// Resolution 该次测速看到的分辨率(如 1920x1080); 仅 app kind 从 m3u8 master 的 RESOLUTION 解析, 其余空串。
	Resolution string `gorm:"column:resolution" json:"resolution"`
	CreatedAt  int64  `gorm:"column:created_at" json:"createdAt"`
}

func (SourceSpeedSample) TableName() string { return "source_speed_sample" }

// SourceSpeedP90 单源近窗口样本的 P90 延时与样本数(聚合查询结果, 非表实体)。
type SourceSpeedP90 struct {
	SourceId string `gorm:"column:source_id" json:"sourceId"`
	P90Ms    int64  `gorm:"column:p90_ms" json:"p90Ms"`
	Samples  int    `gorm:"column:samples" json:"samples"`
}

// SourceSpeedResolution 单源近窗口样本的「主要分辨率」(出现次数最多的非空分辨率; 聚合查询结果)。
type SourceSpeedResolution struct {
	SourceId   string `gorm:"column:source_id" json:"sourceId"`
	Resolution string `gorm:"column:resolution" json:"resolution"`
}

// SiteConfig 站点基础配置 (table: site_config) — 单行, id 固定 1。
type SiteConfig struct {
	Id          int8   `gorm:"column:id;primaryKey" json:"id"`
	SiteName    string `gorm:"column:site_name" json:"siteName"`
	Domain      string `gorm:"column:domain" json:"domain"`
	Logo        string `gorm:"column:logo" json:"logo"`
	Keyword     string `gorm:"column:keyword" json:"keyword"`
	Description string `gorm:"column:description" json:"description"`
	State       int8   `gorm:"column:state" json:"state"`
	Hint        string `gorm:"column:hint" json:"hint"`
	// AdminDefaultTheme 站点级「后台默认主题」(2026-12-19, migration 000082): 未自选主题的后台用户默认用哪套。
	// 取值 dark / light；前台强制暗色，不受此列影响。
	AdminDefaultTheme string `gorm:"column:admin_default_theme" json:"adminDefaultTheme"`
	// TmdbAPIKey TMDB 凭据(v3 key / v4 token)。json:"-" 硬隔离: 公开 /config/site 与
	// 管理端 JSON 都不携带, 管理端读走独立掩码 DTO, 写走独立端点 —— 绝不让凭据序列化出去。
	TmdbAPIKey string `gorm:"column:tmdb_api_key" json:"-"`
	// RegisterMode 注册模式: off(仅后台建号) / open(自由注册) / apply(申请审核)。默认 off 保守关。
	RegisterMode string `gorm:"column:register_mode" json:"registerMode"`
	// ---- 邮件通道(SMTP)配置。**整组列 json:"-" 硬隔离**:
	//   - 本实体经 GET /config/site(公开, 无鉴权 + Cache-Control public)直接序列化出网 ——
	//     smtp_host / smtp_user 属于运维侦察信息(发件邮箱常是站长私人邮箱), 绝不能上公开面;
	//   - 管理端读走独立掩码 DTO(service.MailConfigView), 写走独立端点 /manage/mail/config;
	//   - 站点基础信息表单(SaveSiteConfig)绑定本实体时字段被忽略, ManageService.SaveSite
	//     会从库里回填现值再落库(防 UpdateAll upsert 把 SMTP 配成空)。
	// DB 明文存储与 tmdb_api_key 同口径(后台本就需登录), 不上应用层加密——保持一致避免双标。
	SmtpEnabled  int    `gorm:"column:smtp_enabled" json:"-"`   // 总开关: 0 停发(凭据保留)
	SmtpHost     string `gorm:"column:smtp_host" json:"-"`      // SMTP 服务器
	SmtpPort     int    `gorm:"column:smtp_port" json:"-"`      // 端口(预设 465/587)
	SmtpSecure   string `gorm:"column:smtp_secure" json:"-"`    // ssl / starttls / none
	SmtpUser     string `gorm:"column:smtp_user" json:"-"`      // SMTP 账号(邮箱地址)
	SmtpPass     string `gorm:"column:smtp_pass" json:"-"`      // 鉴权信息(授权码/应用专用密码), 永不出网
	SmtpFromName string `gorm:"column:smtp_from_name" json:"-"` // 发件人显示名
	// MailDailyQuota 出站邮件全局日配额(默认 50, 后台可改): 码/激活/驳回/重置/测试统一计数。
	// 与 SMTP 组一样 json:"-" —— 对外只经 service.MailConfigView 暴露。
	MailDailyQuota int `gorm:"column:mail_daily_quota" json:"-"`
	// ---- 运行参数(后台「系统设置 → 账号与安全 / 采集性能」维护, 均有安全默认值) ----
	// AuthTokenTTLHours 登录态有效期(小时): 只影响之后新签发的 token, 已登录设备按原 exp 到期。
	AuthTokenTTLHours int `gorm:"column:auth_token_ttl_hours" json:"-"`
	// MaxDeviceLogin 单账号同时在线设备数: 下次登录时按新值裁掉最旧设备, 不会立即踢人。
	MaxDeviceLogin int `gorm:"column:max_device_login" json:"-"`
	// SpiderMaxGoroutine 采集并发上限(总): 实际并发 = min(本值, 主站/从站硬上限)。
	SpiderMaxGoroutine int `gorm:"column:spider_max_goroutine" json:"-"`
	// SpiderMasterMaxWorkers 主站采集并发硬上限(默认 12): 主站每页写 movie+search+play 三表,
	// 并发过高会批量 InnoDB 死锁(台账实证), 故单独设上限; 后台可调, 下一轮采集生效。
	SpiderMasterMaxWorkers int `gorm:"column:spider_master_max_workers" json:"-"`
	// SpiderSlaveMaxWorkers 从站采集并发硬上限(默认 8): 从站只写播放源行, 但高并发会瞬时冲击
	// 源站 API(实测 403/限流), 故收敛更低; 后台可调。
	SpiderSlaveMaxWorkers int `gorm:"column:spider_slave_max_workers" json:"-"`
	// ---- 弹幕服务(Danmu)后台配置 ----
	// DanmuEnabled 弹幕总开关: 0 关闭(默认) / 1 启用。json:"-" 硬隔离:
	// 公开 /config/site 不带; 管理端读走独立 DTO(GET /manage/danmu-config), 写走独立端点。
	DanmuEnabled int `gorm:"column:danmu_enabled" json:"-"`
	// LiveNavEnabled 直播顶栏入口开关(000038): 有启用直播源的前提下, web/TV 顶栏导航
	// 是否显示"直播"。非敏感展示开关, 随公开 GET /config/site 直接下发(侧边栏/抽屉
	// 固定显示不消费此列; 无源时前端按 /live/sources 空列表隐藏一切入口)。
	LiveNavEnabled int `gorm:"column:live_nav_enabled" json:"liveNavEnabled"`
	// ImgFallbackHosts 图床域名链(000041, 2026-11-07): 逗号分隔按序尝试 —— 第一个为主图床,
	// 其余为备用域; 前端封面 onerror 后在链内自动切下一个域(图床家族常换域名, 如
	// p.lztutu.com 被局域网 DNS 屏蔽时切 img.lzipic.com)。非敏感展示配置, 随公开
	// GET /config/site 直接下发; 空串 = 不启用回退(前端按现行为渲染)。
	ImgFallbackHosts string `gorm:"column:img_fallback_hosts" json:"imgFallbackHosts"`
	UpdatedAt        int64  `gorm:"column:updated_at;autoUpdateTime:milli" json:"updatedAt"`
	// FileBase blob 对外基址(非 DB 列, 由 ConfigService 用 BLOB_BASE_URL 注入, 随公开
	// GET /config/site 下发)。前端据此识别路径模式下的 blob 前缀; 绝对域模式下出参已是绝对 URL, 前端原样。
	FileBase string `gorm:"-" json:"fileBase"`

	// ShellDefault 壳默认策略（""=auto / web / native）。json:"-" 硬隔离：
	// 本实体经 GET /config/site 直接序列化出网，壳策略属灰度参数，不进公开面；
	// 管理端走独立端点（M4 Task 21）。
	ShellDefault string `gorm:"column:shell_default" json:"-"`
	// ShellNativePercent native 分桶百分比 0..100。同样 json:"-"。
	ShellNativePercent int `gorm:"column:shell_native_percent" json:"-"`
}

func (SiteConfig) TableName() string { return "site_config" }

// AfterFind 站点 logo 存裸 key, 出参拼基址(见 internal/bloburl)。
func (c *SiteConfig) AfterFind(*gorm.DB) error {
	c.Logo = bloburl.Resolve(c.Logo)
	return nil
}

// AppVersion APK 自升级版本 (table: app_version)。
//
// Md5（2026-12-29）：APK 文件的 MD5（小写 32 位），安卓端「复用已下载的缓存包」前拿它
// 校验字节一致（对不上就重新下载）；空 = 未知（老记录），客户端退回版本号 + 签名校验。
type AppVersion struct {
	Id          int64       `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	Channel     int8        `gorm:"column:channel" json:"channel"` // 0 stable / 1 beta
	VersionCode int         `gorm:"column:version_code" json:"versionCode"`
	VersionName string      `gorm:"column:version_name" json:"versionName"`
	ApkUrl      string      `gorm:"column:apk_url" json:"apkUrl"`
	Md5         string      `gorm:"column:md5" json:"md5"` // APK 文件 MD5（小写 32 位, migration 000092）; 空 = 未知
	Changelog   string      `gorm:"column:changelog" json:"changelog"`
	Force       bool        `gorm:"column:force" json:"force"`
	Whitelist   StringSlice `gorm:"column:whitelist;type:json" json:"whitelist"`
	CreatedAt   int64       `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
	// Active 是否生效（2026-12-28 / migration 000086）: 1=生效, 0=失效。
	// 每个 (channel + 灰度白名单) 组同一时间只允许 1 条生效；发新版本自动让同组旧的失效。
	Active bool `gorm:"column:active" json:"active"`
}

func (AppVersion) TableName() string { return "app_version" }

// AfterFind APK 存裸 key, 出参拼基址(见 internal/bloburl)。
func (v *AppVersion) AfterFind(*gorm.DB) error {
	v.ApkUrl = bloburl.Resolve(v.ApkUrl)
	return nil
}

// 文件类型
const (
	FileTypeCover  int = 0 // 影片封面
	FileTypeAvatar int = 1 // 用户头像
)

// FileInfo 图库/二进制元数据 (table: files) — BlobStore 管二进制, 此表只管元数据。
type FileInfo struct {
	Id          int64  `gorm:"column:id;primaryKey;autoIncrement" json:"id"`
	Link        string `gorm:"column:link" json:"link"`
	ObjectKey   string `gorm:"column:object_key" json:"objectKey"`
	Uid         int    `gorm:"column:uid" json:"uid"`
	RelevanceId int64  `gorm:"column:relevance_id" json:"relevanceId"`
	Type        int    `gorm:"column:type" json:"type"`
	Fid         string `gorm:"column:fid" json:"fid"`
	FileType    string `gorm:"column:file_type" json:"fileType"`
	CreatedAt   int64  `gorm:"column:created_at;autoCreateTime:milli" json:"createdAt"`
}

func (FileInfo) TableName() string { return "files" }

// AfterFind link 存裸 key, 出参拼基址(见 internal/bloburl)。
func (f *FileInfo) AfterFind(*gorm.DB) error {
	f.Link = bloburl.Resolve(f.Link)
	return nil
}
