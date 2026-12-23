import type { Card, Episode } from './film'
import type { PageMeta } from './api'

/**
 * 一条源行的行级视图（后台「重复源行」排障用）。
 *
 * 同一 (站点, playFrom) 可能有多行源行：源表唯一键含 match_key，上游改片名
 * （「第四季」→「第4季」）会插入新键行、旧键行留痕，两条共享同一 (站点, playFrom)。
 * 装配只采纳其中一条，被丢弃的那条以前在后台完全看不到。
 */
export interface ManageSourceRow {
  rowId: number
  matchKey: string
  /** 0=片名键(主份) 1=豆瓣键(副本)；存量有回填误标，仅供参考，判据以「是否采纳」为准 */
  dupCopy: number
  sourceVodId: number
  episodeCount: number
  updatedAt: number
  /** 该行是否被采纳（前台装配用的就是这条）；一组里恒有且仅有一条 true */
  chosen: boolean
}

/** 后台影片详情的单个播放源(GET /manage/films/:mid/detail) */
export interface ManageFilmSource {
  siteId: string
  siteName: string
  playFrom: string
  master: boolean
  /** 采纳行的源站影片 vod id（0=旧行未知）；后台「重采」弹窗可据此按 id 精确采 */
  sourceVodId?: number
  episodes: Episode[]
  /** 仅当该 (站点, playFrom) 有多行时下发；顺序 = 采纳行在前、其余按 id 升序 */
  rows?: ManageSourceRow[]
}

/** 后台影片详情影片主体(entity.Movie 子集, 仅取后台要展示的字段) */
export interface ManageMovie {
  mid: number
  name: string
  cover: string
  /** 豆瓣评分 / 豆瓣 subject id（后台详情回传整行 movie 时带） */
  dbScore?: number
  dbId?: number
  /** TMDB 身份（000083，横图回填命中时记录；0/'' = 未匹配） */
  tmdbId?: number
  tmdbKind?: string
  cName?: string
  year?: number
  area?: string
  language?: string
  director?: string
  actor?: string
  content?: string
  remarks?: string
  subTitle?: string
  state?: string
  /** 软删时间(ms), >0 = 影片在回收站(后台详情接口含已软删影片并回传该字段) */
  deletedAt?: number
}

/** GET /manage/films/:mid/detail 响应 */
export interface ManageFilmDetailResp {
  movie: ManageMovie
  sources: ManageFilmSource[]
}

/** 按片名搜索单条命中(spider.SearchHit) */
export interface SourceSearchHit {
  sourceVodId: number
  name: string
  year: number
  typeName: string
  remarks: string
  cover: string
  episodes: number
}

/** 单源按片名搜索/采集结果(SpiderSearch / CollectFilm) */
export interface SourceFilmResult {
  sourceId: string
  sourceName: string
  master: boolean
  hits?: SourceSearchHit[]
  /** 采集落库的影片条数（单源单片恒为 1；要展示「入库多少集」请看 episodes） */
  collected: number
  /** 采集到的集数合计（后端按最长线路计；0/缺省=未知） */
  episodes?: number
  error?: string
  /**
   * 同名多版本候选: 单源精确采集(sourceId+mid/keyword)时, 若该源搜到多个同名影片
   * 无法判定采哪个, 后端返回候选列表且 collected=0(未采集), 需用户选定某版本后
   * 再以 {sourceId, vodId} 精确采集。
   */
  candidates?: SourceSearchHit[]
}

/**
 * POST /manage/spider/collect-film 入参。三种用法:
 * - 单源精确: {sourceId, mid} 或 {sourceId, keyword} → 返回单个 SourceFilmResult(可能含 candidates)
 * - 按选中版本采: {sourceId, vodId} → 直接采该 vod
 * - 多源: {keyword, sources?} → 返回 SourceFilmResult[]
 */
export interface CollectFilmPayload {
  keyword?: string
  mid?: number
  sources?: string[]
  /** 单源精确/按版本采集时的目标采集源 id */
  sourceId?: string
  /** 按选中版本采集时的源站影片 vod id(取自 SourceSearchHit.sourceVodId) */
  vodId?: number
}

/** 后台影片搜索参数（GET /manage/films, camelCase） */
export interface ManageFilmSearchParams {
  keyword?: string
  pid?: number
  cid?: number
  /** 分类级联多选(000037 批次): 逗号分隔的分类 id 串(`catIds=5,9`) —— 勾顶级命中其
   *  全部子分类影片(pid=父顶级), 勾子级/直挂命中 cid; 与 pid/cid 单值互斥使用。
   *  用逗号串而非数组: axios 默认数组序列化是 catIds[]=/repeated, gin c.Query 只认单值。 */
  catIds?: string
  page?: number
  size?: number
  /** 排序键: hot(热度, 默认) / latest(最新上映) / update_stamp(最近更新) / score(评分) */
  sort?: string
  /** 软删态过滤：active=仅在架(默认) / deleted=回收站 / all=全部 */
  status?: ManageFilmStatus
}

/** 后台影片列表的软删态过滤值 */
export type ManageFilmStatus = 'active' | 'deleted' | 'all'

/** 后台影片列表行：公开 Card + 软删标记（deletedAt>0 即在回收站） */
export interface ManageFilmRow extends Card {
  deletedAt?: number
  /** movie_play_source 源行数（同站补采行各计一条）；统计失败缺省，前端按"—"显示 */
  sourceCount?: number
}

/** 后台影片搜索响应（{list, page}） */
export interface ManageFilmSearchResp {
  list: ManageFilmRow[]
  page: PageMeta
}

/** 后台手动新增影片 payload（POST /manage/films） */
export interface FilmAddPayload {
  mid?: number
  name: string
  enName?: string
  cid?: number
  pid?: number
  cName?: string
  cover?: string
  subTitle?: string
  area?: string
  language?: string
  year?: number
  director?: string
  actor?: string
  classTag?: string
  content?: string
  remarks?: string
  state?: string
}

/** 站点基础信息（对齐后端 BasicConfig） */
export interface SiteBasic {
  siteName: string
  logo: string
  keyword: string
  /**
   * 站点描述（后端 json 标签为 describe，注意不是 description）
   * 模板/SEO 用
   */
  describe: string
  domain?: string
  /** 站点开关 0/1（后端 state bool） */
  state?: boolean
  /** 站点关闭时的提示语 */
  hint?: string
  /** 图床域名链（000041, 2026-11-07）：逗号分隔按序尝试 —— 第一个为主图床, 其余为备用域;
   *  封面 onerror 后在链内自动切下一个域。空 = 不启用回退。 */
  imgFallbackHosts?: string
  /** 站点级「后台默认主题」(000082, 2026-12-19): 未自选主题的后台用户默认用哪套；dark / light */
  adminDefaultTheme?: 'dark' | 'light'
}

/** 接口返回类型：0=JSON 1=XML（与后端 CollectResultModel 对齐） */
export type CollectResultModel = 0 | 1

/** 采集站等级：0=主站 1=附属（与后端 SourceGrade 对齐） */
export type SourceGrade = 0 | 1

/** 采集资源类型：0=视频 1=文章 2=演员 3=角色 4=网站（与后端 ResourceType 对齐） */
export type CollectType = 0 | 1 | 2 | 3 | 4

/** 采集源（对齐后端 FilmSource） */
export interface CollectSource {
  /** 唯一 ID（后端字符串 uuid） */
  id: string
  /** 采集站点备注名 */
  name: string
  /** 采集链接（后端字段名 uri） */
  uri: string
  /** 站点网址(可选, 后台展示/点名称跳转用) */
  siteUrl?: string
  /** 接口返回类型 0=json 1=xml */
  resultModel: CollectResultModel
  /** 站点等级 0=主站 1=附属 */
  grade: SourceGrade
  /** 是否同步图片 */
  syncPictures: boolean
  /** 采集资源类型 0..4 */
  collectType: CollectType
  /** 是否启用 */
  state: boolean
  /** 采集时间间隔 单位 ms */
  interval: number
  /** 更新时间（后端 updated_at，毫秒时间戳） */
  updatedAt: number
}

/** 采集源 options（用于下拉） */
export interface CollectOption {
  id: string
  name: string
}

/** 采集执行参数（对齐后端 CollectParams） */
export interface CollectParams {
  /** 资源站 id（单个） */
  id: string
  /** 资源站 id 列表（批量时） */
  ids: string[]
  /** 采集时长（小时） */
  time: number
  /** 是否批量 */
  batch: boolean
}

/** 定时任务（对齐后端 FilmCollectTask） */
export interface CronTask {
  /** 唯一 uid */
  id: string
  /** 关联的采集站 id 列表 */
  ids: string[]
  /** 采集时长（小时） */
  time: number
  /** 旧 cron 表达式（可选，保留兼容；迁移后不再用于调度） */
  spec?: string
  /** 友好文本周期（统一时间语义）：every:30m / daily:03:00 / weekly:1 03:00 */
  schedule: string
  /** 任务类型 0=自动更新已启用站点 1=更新 ids 2=补采失败页 */
  model: 0 | 1 | 2
  /** 启用 */
  state: boolean
  /** 备注 */
  remark?: string
  /** 上次运行时间(ms, 0=尚无运行记录) */
  lastRunAt?: number
  /** 上次运行状态: running | success | failed | canceled */
  lastStatus?: string
  /** 上次失败原因 */
  lastError?: string
  /** 上次运行结果摘要 */
  lastMessage?: string
}

/** 任务运行台账单条(GET /manage/tasks/runs) */
export interface TaskRun {
  id: number
  /** 触发来源: cron 定时 / manual 手动 */
  kind: 'cron' | 'manual'
  /** 任务类型: collect | recover | category_cover | hot_refresh */
  type: 'collect' | 'recover' | 'category_cover' | 'hot_refresh'
  /** 定时任务 id(非定时触发为 0) */
  cronId: number
  /** 采集源 id(采集/覆盖类) */
  sourceId: string
  /** 任务显示名 */
  name: string
  /** 采集时长: -1 全量 / >0 增量小时 */
  hours: number
  /** 状态: running | success | failed | canceled */
  status: 'running' | 'success' | 'failed' | 'canceled'
  /** 已忽略（异常处理：不再提示；不删行） */
  ignored?: boolean
  /** 总页数 */
  total: number
  /** 成功页数 */
  done: number
  /** 失败页数 */
  failed: number
  /** 结果摘要 */
  message: string
  /** 失败原因 */
  error: string
  /** 开始时间(ms) */
  startedAt: number
  /** 结束时间(ms) */
  endedAt: number
}

/** GET /manage/tasks/overview 统计卡 */
export interface TaskOverview {
  running: number
  todaySuccess: number
  todayFailed: number
  /** 今日失败中已自愈（之后同任务跑成功过）的条数 */
  todayHealed?: number
  pendingFailures: number
}

/** 影片分类 */
export interface FilmClass {
  id: number
  pid: number
  name: string
  /** 顶栏导航显示: 000037 起仅一级有意义(二级不再消费此列), 控制 web 顶部导航 */
  show: boolean
  /** 侧边栏显示: 桌面常驻侧栏 + 移动抽屉, 一级与二级各自独立可设(000037 新增) */
  sidebarShow: boolean
  /** 影片可见性: false = 该分类影片从公开列表/搜索全部剔除(与 show/sidebarShow 独立);
   * 服务端强制联动: 置 false 时节点+子孙两开关一并置 false */
  filmVisible: boolean
  /** 在架影片数(后端 ListCategories 附带; 计数失败缺省) */
  filmCount?: number
  sort?: number
  children?: FilmClass[]
}

/** 文件项（FileGallery 列表项） */
export interface FileItem {
  id: number | string
  name: string
  url: string
  size?: number
  type?: string
  createdAt?: number
}

/** 后端通用分页(字段名对齐服务端 dto.PageMeta: current/size/total/pageCount) */
export interface BackendPage {
  total: number
  current: number
  size: number
  pageCount?: number
}

/** PhotoWall 响应：{ list, page } */
export interface PhotoWallResp {
  list: FileItem[]
  page: BackendPage
}

/** 仪表盘统计（GET /manage/dashboard, 后端 service.DashboardData） */
export interface DashboardStat {
  filmCount?: number
  /** 当前启用采集源数 */
  collectCount?: number
  cronCount?: number
  todayNew?: number
  weekNew?: number
  /** 待补采的失败页数 */
  pendingFails?: number
}

/** 仪表盘按天趋势一点（GET /manage/dashboard/trends；date = YYYY-MM-DD，缺日已由后端补 0） */
export interface DayCount {
  date: string
  count: number
}

/** 仪表盘按天趋势（趋势条 / sparkline / delta 数据源） */
export interface DashboardTrends {
  days: number
  /** 每日新增影片 */
  newFilms: DayCount[]
  /** 每日 PV（埋点 pv 事件） */
  pv: DayCount[]
  /** 每日异常事件数 */
  errors: DayCount[]
}

/** 在线会话明细(管理后台"在线明细"表单一行, GET /manage/online/overview) */
export interface OnlineSession {
  sid: string
  ip: string
  /** 登录用户 id(游客为 0/缺省) */
  uid?: number
  /** 登录用户昵称(服务端回填; 游客空) */
  username?: string
  watching: boolean
  ua?: string
  /** 最近一次心跳的页面路径(仅 pathname, 不含 query/影片标识) */
  path?: string
  /** 本次统计周期内访问过的页面路径(已去重, 上限 10 条; 每日/近7天明细跨天取最近一天) */
  paths?: string[]
  /** IP 归属地(离线库回填; 内网/未命中空) */
  ipRegion?: string
  /** 访问次数: 同一会话距上次心跳 ≥30min 记一次, 跨天重置(近7天为各天之和) */
  visits?: number
  firstSeen: number
  lastSeen: number
  /** 仅每日/近7天明细(daily-sessions)返回时有效: 该会话当前是否活跃(30 分钟内有过心跳) */
  online?: boolean
}

/** 今日/近7天访问用户明细（GET /manage/online/daily-sessions?days=1|7） */
export interface DailySessionsResp {
  days: number
  sessions: OnlineSession[]
}

/** 在线概览（GET /manage/online/overview, Redis 实时值） */
export interface OnlineOverview {
  /** 在线人数: 登录按 uid / 游客按 IP 去重 */
  uv: number
  /** 实时页面访问次数(近 30 分钟窗口内, 不去重; 首载/路由切换各计一次) */
  pv: number
  watching: number
  /** 近 30 分钟机器人来源数(单独统计; 机器人请求不入 uv/pv) */
  bots?: number
  /** 今日累计(自然日滚动) */
  today: {
    /** 今日去重人数 */
    uv: number
    /** 今日页面访问次数(不去重, 同实时 PV 口径) */
    pv: number
    /** 今日峰值活跃(30 分钟窗口内的会话数最高值) */
    peak: number
    /** 今日机器人请求次数(被过滤掉的爬虫心跳) */
    botPV?: number
    /** 机器人请求按命中原因拆分: ua / webdriver / header / datacenter / behavior, 合计等于 botPV */
    botReasons?: Record<string, number>
  }
  sessions: OnlineSession[]
}

/** 采集失败台账一行（GET /manage/collect-failures, 后端 entity.CollectFailure） */
export interface CollectFailure {
  id: number
  sourceId: string
  /** 失败的页码 */
  pageNo: number
  /** 发起采集时的时长参数：0=全量，>0 增量小时 */
  hours: number
  cause: string
  /** 0 待补采 / 1 已处理 */
  status: 0 | 1
  /** 重复失败次数 */
  attempts: number
  createdAt: number
}

/** 一轮补采的统计（POST /manage/collect-failures/recover 的回执里不含，仅供后续扩展） */
export interface RecoverStat {
  scanned: number
  widened: number
  replayed: number
  failed: number
  busy: number
}

/** 首页轮播 Banner（GET /manage/banners, 后端 entity.Banner） */
export interface Banner {
  id: number
  title: string
  subtitle: string
  /** 横图（宽幅主视觉） */
  image: string
  /** 竖图（窄屏/兜底） */
  poster: string
  /** 关联影片（跳详情）；0=不关联 */
  mid: number
  /** 自定义跳转（站内路径或外链）；优先于 mid */
  link: string
  /** 越小越靠前 */
  sort: number
  /** 0 启用 / 1 停用 */
  state: number
  /** 生效起（ms）；0=不限 */
  startAt: number
  /** 生效止（ms）；0=不限 */
  endAt: number
  createdAt?: number
  updatedAt?: number
}

/** 生效轮播位（GET /manage/banners/effective 的 active / 前台 GET /banners，后端 EffectiveSlide）。
 *  口径：手动配置位排前 + 热榜自动补位，共前 5 位，与首页大图完全同源。 */
export interface EffectiveSlide {
  /** banner=手动配置位 / fallback=热榜自动补位 */
  source: 'banner' | 'fallback'
  /** source=banner 时的配置 id */
  bannerId?: number
  mid?: number
  name: string
  subtitle?: string
  /** 生效中的宽幅主视觉：配置横图，或自动位的 TMDB 回填横图（空=尚未回填） */
  image?: string
  /** 竖图/封面 */
  poster?: string
  link?: string
  sort?: number
  state?: number
  /** 以下 4 项为后端 enrichMeta 按 mid 补齐的影片元信息(前台首页大图描述行同源):
   *  豆瓣评分(无分缺省) */
  dbScore?: number
  /** 类型标签(如 "动作,冒险"; 无缺省) */
  classTag?: string
  /** 豆瓣榜位(1 起; 不在榜缺省) */
  hotRank?: number
  /** 榜单中文名(如 "热门电影"; 不在榜缺省) */
  hotBoard?: string
  /** 候选位: 大陆保底替换进来的位(需求②)。仅后台返回, 管理页标「大陆保底」 */
  guaranteed?: boolean
  /** 仅后台管理接口返回：手动位对应的完整配置行（编辑表单回填用），前台不返回 */
  banner?: Banner
}

/** 未生效配置行关联影片的元信息(后端 enrichInactive 按 mid 批量补齐, 需求⑥)。
 *  已停用/缺图/过期等行也要能在管理页看到评分/标签/榜位/封面, 便于判断是否启用。 */
export interface InactiveMeta {
  name?: string
  dbScore?: number
  classTag?: string
  hotRank?: number
  hotBoard?: string
  area?: string
  year?: number
  remarks?: string
  cover?: string
  backdrop?: string
}

/** 未生效配置行（不参与展示与自动补位，管理页折叠区） */
export interface InactiveBanner extends Banner {
  /** disabled=已停用 / noimage=缺横竖图 / pending=未开始 / expired=已过期 / overflow=超出前5位 */
  reason: 'disabled' | 'noimage' | 'pending' | 'expired' | 'overflow'
  /** 关联影片的元信息(无 mid/已删/查不到时缺省) */
  meta?: InactiveMeta
}

/** 后台轮播管理视图：生效位 + 未生效配置行 */
export interface BannerBoard {
  active: EffectiveSlide[]
  /** 前 liveCount 位对外生效(首页大图); 其余 active 项为热榜候选位 */
  liveCount?: number
  inactive: InactiveBanner[]
}

/** POST /manage/hot/refresh 返回的一轮榜单刷新观测值(service.HotRefreshReport) */
export interface HotRefreshReport {
  at: number
  /** 榜单条目数(含跨榜重复) */
  fetched: number
  /** 匹配到本地影片的部数 */
  matched: number
  /** 掉榜回落的部数 */
  fellOff: number
  /** 回填 db_id 的部数 */
  dbIdFilled: number
  /** 回填 db_score 的部数 */
  scoreFilled: number
  /** 快照超期被动回落的部数 */
  cleared: number
  /** 实际写入行数(movie 表) */
  applied: number
  pages: number
  empty: number
  skipped: number
  elapsedMs: number
  err?: string
}

// ---- 用户管理 ----

/** 后台用户行(gorm.Model 序列化: ID/CreatedAt/UpdatedAt 无 json tag, 保持 Go 字段名) */
export interface ManageUserRow {
  /** 邮箱（可空：后台手工建号的旧账号没有邮箱） */
  email?: string
  ID: number
  userName: string
  role: number
  disabled: number
  CreatedAt: string
  UpdatedAt: string
}

export interface ManageUserListResp {
  list: ManageUserRow[]
  page: { current: number; size: number; total: number }
}

/* ============== 注册审核（apply 模式, /manage/register/applies） ============== */

/** 注册申请状态（后端 entity: 0 待审 / 1 已通过待激活 / 2 已驳回） */
export type RegisterApplyStatus = 0 | 1 | 2

/** 后台审核列表行（后端 entity.RegisterApply; 时间 Go time.Time → RFC3339 串） */
export interface RegisterApplyRow {
  id: number
  userName: string
  email: string
  /** 申请自述/邀请人（管理员审核参考） */
  reason: string
  /** 申请来源 IP, 识别同源批量申请 */
  sourceIp: string
  status: RegisterApplyStatus
  /** 驳回理由（status=2 时有值） */
  rejectReason: string
  reviewedBy: number
  /** 审核时间（未审核为 null —— 后端 2026-10-23 起可空时间列出 NULL, 不再是零值串） */
  reviewedAt: string | null
  /** 激活完成时间（未激活为 null） */
  activatedAt: string | null
  createdAt: string
}

/** 通过 / 驳回 / 补发激活邮件的响应（warning=邮件发送失败原文, 空=已正常发送） */
export interface RegisterApplyActionResp {
  id: number
  approved?: boolean
  rejected?: boolean
  resent?: boolean
  warning: string
}

/* ============== 邮件与注册配置（后台 /manage/mail/*） ============== */

/** SMTP 服务商预设（后端内置表，仅默认值，host/port/secure 均可手改） */
export interface SmtpPreset {
  id: string
  name: string
  host: string
  port: number
  secure: 'ssl' | 'starttls' | 'none'
  note: string
}

/** GET /manage/mail/config 响应（凭据只回掩码，明文永不回传） */
export interface MailConfigResp {
  registerMode: 'off' | 'open' | 'apply'
  smtpEnabled: number
  smtpHost: string
  smtpPort: number
  smtpSecure: 'ssl' | 'starttls' | 'none'
  smtpUser: string
  smtpFromName: string
  /** 全局出站日配额（码/激活/驳回/重置/测试统一计数；默认 50，1~1000） */
  mailDailyQuota: number
  smtpPassMasked: string
  smtpPassSet: boolean
  presets: SmtpPreset[]
}

/** PUT /manage/mail/config 请求体（smtpPass 空串 = 不修改已存值） */
export interface MailConfigUpdate {
  registerMode: 'off' | 'open' | 'apply'
  smtpEnabled: number
  smtpHost: string
  smtpPort: number
  smtpSecure: 'ssl' | 'starttls' | 'none'
  smtpUser: string
  smtpPass?: string
  smtpFromName: string
  /** 0/省略 = 不修改已存值；1~1000 有效 */
  mailDailyQuota: number
}

/** POST /manage/mail/test 请求体（表单值 + 测试收件邮箱） */
export interface MailTestReq extends MailConfigUpdate {
  to: string
}

/** 弹幕平台标识（与 danmu-service 壳 ID_PREFIX 一致） */
export type DanmuProvider = 'bilibili' | 'tencent' | 'iqiyi' | 'youku'

/** GET /manage/danmu-config 响应（弹幕总开关 + 开放平台白名单 + 平台全集） */
export interface DanmuConfigResp {
  /** 0 关闭（默认）/ 1 启用 */
  enabled: number
  /** 开放平台白名单，空 = 未开放任何平台 */
  providers: DanmuProvider[]
  /** 平台全集（前端展示可选，与壳 ID_PREFIX 同步） */
  all: DanmuProvider[]
}

/** PUT /manage/danmu-config 请求体 */
export interface DanmuConfigUpdate {
  enabled: number
  providers: DanmuProvider[]
}

/** GET/PUT /manage/settings 运行参数（存 site_config，都是"下次生效"） */
export interface RuntimeSettings {
  /** 登录有效期(小时)，只影响之后新签发的 token */
  authTokenTtlHours: number
  /** 单账号在线设备数，下次登录时裁掉最旧设备 */
  maxDeviceLogin: number
  /** 采集并发总上限；实际并发 = min(本值, 主站/从站硬上限, 页数)，下一轮采集生效 */
  spiderMaxGoroutine: number
  /** 主站采集并发硬上限（默认 12）：主站每页写三表，过高易批量死锁 */
  spiderMasterMaxWorkers: number
  /** 从站采集并发硬上限（默认 8）：过高易触发源站限流/403 */
  spiderSlaveMaxWorkers: number
}

/** GET /manage/sessions 一条在线登录会话（当前生效的 token） */
export interface LoginSessionRow {
  /** 会话 id(sha256 摘要)，踢人用 */
  id: string
  userId: number
  userName: string
  ip: string
  ua: string
  /** 登录时间(unix 秒) */
  loginAt: number
  /** 最近活跃(unix 秒，请求节流 60s) */
  lastSeen: number
}

export interface LoginSessionResp {
  list: LoginSessionRow[]
  total: number
}

/** TMDB 检索候选（GET /manage/films/:mid/tmdb/candidates；后台「回填横图」先看条目再选） */
export interface TmdbCandidate {
  id: number
  kind: string // movie / tv
  title: string
  year: number
  backdropPath: string
  posterPath: string
  overview: string
  /** w780 预览图 */
  image: string
  /** w300 小图 */
  thumb: string
}
