/**
 * 直播（直播源 + 频道）类型。
 * 服务端解析 m3u 出频道列表（带缓存），web 只消费解析结果。
 */

/** 公开直播源（不含 url —— 频道地址属于内部信息） */
export interface LiveSource {
  id: number
  name: string
}

export interface LiveSourcesResp {
  sources: LiveSource[]
}

/** 公开直播频道 */
export interface LiveChannel {
  name: string
  group: string
  logo: string
  url: string
  /** EPG 匹配首选键（m3u tvg-id）；服务端 omitempty，未配置就不下发 */
  tvgId?: string
  /** EPG 匹配兜底键（m3u tvg-name）；服务端 omitempty */
  tvgName?: string
  /** 探源: 流可达（null = 未探测） */
  alive?: boolean | null
  /** 探源: 响应带 Access-Control-Allow-Origin（false = 浏览器跨域拉不到, 前台置灰） */
  cors?: boolean | null
}

export interface LiveChannelsResp {
  id: number
  name: string
  channels: LiveChannel[]
}

/** 频道分组（web 侧按 group 字段聚合展示） */
export interface LiveChannelGroup {
  name: string
  channels: LiveChannel[]
}

/** 管理端直播源（完整字段） */
export interface LiveSourceManage {
  id: number
  name: string
  url: string
  remark: string
  sort: number
  /** 0 启用 / 1 停用（站内开关同口径） */
  state: number
  createdAt: number
  updatedAt: number
  // 健康度阶梯停用（迁移 000078）
  failStreak: number
  disabledUntil: number
  lastFailAt: number
  /** XMLTV 节目单地址（迁移 000080）；空串 = 该源不提供节目单 */
  epgUrl: string
  /**
   * 节目单来源三态（服务端派生，决定详情头怎么措辞）：
   * own = 源自配了地址 / global = 跟随全局默认（服务端内置 CN EPG）/
   * off = 已关闭回落（源没配且全局默认被关）
   *
   * 为什么不由前端从 epgUrl 推：全局默认取决于服务端环境变量
   * LIVE_EPG_DEFAULT_URL，前端看不到它，否则「跟随全局」与「已关闭」无法区分。
   * 可选（undefined）= 旧服务端或新增后立即使用本地回填行。
   */
  epgSource?: 'own' | 'global' | 'off'
  /** 源类型（迁移 000079）：0 = m3u 播放列表；1 = 咪咕内置（url 存 vomsID） */
  kind: number
}

/** 管理端直播源写入 */
export interface LiveSourceInput {
  name: string
  url: string
  remark: string
  sort: number
  /** 0 启用 / 1 停用；缺省启用 */
  state: number
  /** XMLTV 节目单地址；空串 = 不提供节目单（指南列不显示） */
  epgUrl?: string
  /** 源类型：0/缺省 = m3u；1 = 咪咕内置（url 存 vomsID，可空） */
  kind?: number
}

/** 频道覆盖层写入（解析频道 hidden/displayName; 自定义频道 name/groupName） */
export interface LiveChannelInput {
  sourceId: number
  url: string
  name?: string
  groupName?: string
  hidden?: boolean
  displayName?: string
}

/** 后台频道视图（解析+覆盖层合并, 含隐藏项） */
export interface LiveChannelManage {
  name: string
  group: string
  url: string
  hidden: boolean
  isCustom: boolean
  /** 当前**生效**名 = displayNameOverride 非空 ? 覆盖值 : defaultName */
  displayName: string
  /** 内置表给出的默认中文名（空 = 无映射）；自定义频道恒空 */
  defaultName?: string
  /**
   * **仅**人工写库的覆盖值（空 = 未覆盖）。
   *
   * 整行回传类操作（隐藏开关）必须回传**它**而不是 displayName：
   * 回传生效名会把内置表默认值写成覆盖值，之后改表对该频道不再生效。
   */
  displayNameOverride?: string
  /**
   * 该频道是否已有非上游原名的显示名（服务端派生）。
   * false = 直播页上这个频道显示的是**英文原名**（尚未映射）。
   */
  mapped?: boolean
  /** 上游 tvg-id（含 @画质 后缀）；未映射时供运维直接复制进映射表 */
  tvgId?: string
  alive?: boolean | null
  cors?: boolean | null
  /** 最近一次探测时间（ms，服务端下发；无记录不发） */
  healthAt?: number | null
}

export interface LiveChannelsManageResp {
  id: number
  name: string
  channels: LiveChannelManage[]
  /** 上游拉取失败（服务端 err != nil 时置位）; 此时 channels 仅剩可用部分（自定义频道等）, 前端需区分「失败」与「真的 0 频道」 */
  fetchFailed?: boolean
}

/** 单频道探源结果 */
export interface LiveProbeResult {
  url: string
  name: string
  alive: boolean
  cors: boolean
}

/** 一条节目的时间区间（epoch 毫秒；服务端已把 XMLTV 偏移归一为绝对时间）。 */
export interface LiveProgramme {
  title: string
  startMs: number
  stopMs: number
  desc?: string
}

/** 单频道的「正在播 / 接下来」。 */
export interface LiveEpgNowItem {
  /** 频道地址（与 channel.url 对齐，作为唯一键） */
  url: string
  now?: LiveProgramme
  next?: LiveProgramme
}

/** GET /live/sources/:id/epg/now 整源批量节目信息。 */
export interface LiveEpgNowResp {
  sourceId: number
  channels: LiveEpgNowItem[]
}
