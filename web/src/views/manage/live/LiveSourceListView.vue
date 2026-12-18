<script setup lang="ts">
/**
 * 管理端·直播源维护：左侧源栏选源 + 右侧频道常驻（2026-12-03 改版, 计划 §3 方案 A）。
 * 后端：GET/POST /manage/live-sources，PUT/DELETE /manage/live-sources/:id
 *   GET/PUT/DELETE /manage/live-channels
 * 探源改为端侧执行——服务器无 IPv6 出口导致探测结果不可靠。
 *
 * 结构: 桌面 ≥1024 = 左源栏(260px 固定) + 右频道区(详情头 + 工具栏 + 频道表 + 分页);
 *   平板 768–1023 = 源栏退化为顶部横向条, 频道区独占整宽;
 *   移动 <768 = 两级(源卡片列表 → 频道页, 带返回)。
 * 点源卡片即切源, 不再有「频道管理」弹窗 —— 打开页面默认选中首源, 右侧直接显示频道(AC1/AC2)。
 * 源卡片第二行只有频道数(+ 失败提示), 不显示节目单(用户拍板 #1)。
 *
 * 弹窗口径: 新增/编辑直播源(含独立校验+提交)经 openManageDialog 函数化发起;
 * 一次性小弹窗(自定义频道/改名)保留组件式 ManageSheet。写操作: useAsyncAction 收敛 ——
 * 源级共用一实例(替代 rowBusyId 互斥)、频道操作共用一实例(保住「任一在途全行禁用」语义),
 * 请求传 {silent:true}, 文案由 run/业务分支单点。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import type { LiveChannelManage, LiveSourceManage } from '@/types/live'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import { probeLiveChannelsLimited } from '@/utils/live'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import ManageSheet from '@/components/manage/ManageSheet.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import { useClientPagedList } from '@/composables/useClientPagedList'
import { openManageDialog } from '@/composables/useManageDialog'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { useViewMode } from '@/composables/useViewMode'
import { formatDateTime } from '@/utils/format'
import LiveSourceFormDialog from './LiveSourceFormDialog.vue'
import type { LiveSourceFormPayload } from './LiveSourceFormDialog.vue'

const { isMobile, isTablet } = useViewMode()

const loading = ref(true)
/** 加载失败信息（非空时显示错误态 + 重试，不显示空态文案） */
const error = ref('')
/** 直播顶栏入口开关 (000038): 挂载时一次读, 保存后页面不会自动刷新因此需用户返回重进;
 * 若希望刷新后同步, 可监听路由变化在此重新 load, 现阶段够用。 */
const liveNavOn = ref(true)
async function loadLiveNav(): Promise<void> {
  try {
    const v = await manageApi.live.getLiveNav()
    liveNavOn.value = v.liveNavEnabled !== false
  } catch {
    liveNavOn.value = true // 后端缺字段或异常兜底为开, 与迁移前行为一致
  }
}
// 顶栏开关独立实例: 与源行/频道操作互不阻塞
const { run: runNav } = useAsyncAction()
async function toggleLiveNav(on: boolean): Promise<void> {
  await runNav({
    action: async () => {
      await manageApi.live.updateLiveNav(on, { silent: true })
      liveNavOn.value = on
    }
  })
}
const sources = ref<LiveSourceManage[]>([])
/** 频道数预览（id → 数量；加载中/失败为 null） */
const channelCounts = ref<Record<number, number | null>>({})

/** 频道数展示文案: 停用源显示 — (不预取), 加载中/失败分别提示 */
function countText(s: LiveSourceManage): string {
  if (s.state !== 0) return '—'
  const v = channelCounts.value[s.id]
  if (v === undefined) return '加载中…'
  if (v === null) return '获取失败'
  return `${v} 个频道`
}

/**
 * 节目单来源文案（服务端下发的三态，不自行从 epgUrl 推）。
 *
 * 为什么分「跟随全局默认」与「已关闭回落」：两者源的 epg_url 都是空串，
 * 但前者**是有节目单的**（服务端内置 CN EPG）。都笼统写「未配置」会诱导管理员
 * 去补一个不必要的地址，而「已关闭」又看不出是运维主动关掉的。
 */
function epgSourceText(s: LiveSourceManage): string {
  switch (s.epgSource) {
    case 'own':
      return '源自有地址'
    case 'global':
      return '跟随全局默认'
    case 'off':
      return '已关闭回落'
    default:
      return '—' // 旧服务端无此字段
  }
}

/**
 * 健康度展示文案（迁移 000078 阶梯停用）。
 * 0 次失败 → 正常；停用中 → 冷却中·剩余 Xs；长期停用 → 已停用。
 */
function healthText(s: LiveSourceManage): string {
  // 咪咕内置源**不参与**服务端探源与健康阶梯（migu:// 探不通，探了就必挂），
  // 所以这里不能说「正常/冷却中」——那是 m3u 源的口径。
  if (s.kind === 1) return '频道树·不探源'
  if (s.failStreak <= 0) return '正常'
  // 长期停用哨兵 MaxInt64 必须先判，否则会被算成"冷却中·巨大秒数"
  if (s.disabledUntil >= Number.MAX_SAFE_INTEGER) return '已停用'
  if (s.disabledUntil > Date.now()) return `冷却中 · ${Math.max(1, Math.round((s.disabledUntil - Date.now()) / 1000))}s`
  return '已停用'
}

/** 恢复直播源健康：清失败计数与停用期后重新拉列表 */
const resetting = ref<Record<number, boolean>>({})
async function resetHealth(row: LiveSourceRow): Promise<void> {
  resetting.value[row.id] = true
  try {
    await manageApi.live.resetLiveSourceHealth(row.id)
    await load()
    toast('success', `已恢复「${row.name}」`)
  } finally {
    resetting.value[row.id] = false
  }
}

/** 源卡片/详情头共用行: 源 + 派生「频道数 / 健康 / 类型 / 地址」文案 */
interface LiveSourceRow extends LiveSourceManage {
  channelCountText: string
  healthText: string
  epgSourceText: string
  kindText: string
  urlText: string
  updatedText: string
}
const rows = computed<LiveSourceRow[]>(() =>
  sources.value.map((s) => ({
    ...s,
    channelCountText: countText(s),
    healthText: healthText(s),
    epgSourceText: epgSourceText(s),
    kindText: kindText(s),
    urlText: urlText(s),
    updatedText: formatDateTime(s.updatedAt)
  }))
)

/** 源类型文案。 */
function kindText(s: LiveSourceManage): string {
  return s.kind === 1 ? '咪咕' : 'm3u'
}

/** 地址列文案：咪咕存的是 vomsID，直接显示会让人以为地址丢了。 */
function urlText(s: LiveSourceManage): string {
  if (s.kind === 1) return s.url ? `频道树（vomsID: ${s.url}）` : '频道树（默认根）'
  return s.url
}

/** 状态点取色档: 停用 → 灰; 失败过 → 黄; 正常 → 绿 */
function dotState(s: LiveSourceManage): 'ok' | 'warn' | 'off' {
  if (s.state !== 0) return 'off'
  return s.failStreak > 0 ? 'warn' : 'ok'
}

/* ---------- 选源（左栏/移动端一级共用） ---------- */
const selectedSourceId = ref<number | null>(null)
/** 移动端: false = 源列表(一级), true = 频道页(二级) */
const mChannelOpen = ref(false)
const srcSearch = ref('')
const selected = computed<LiveSourceRow | null>(
  () => rows.value.find((r) => r.id === selectedSourceId.value) ?? null
)
/** 左栏/移动端一级的搜索过滤（只影响列表展示, 不改选中） */
const filteredSources = computed<LiveSourceRow[]>(() => {
  const kw = srcSearch.value.trim().toLowerCase()
  if (!kw) return rows.value
  return rows.value.filter(
    (r) => r.name.toLowerCase().includes(kw) || r.urlText.toLowerCase().includes(kw)
  )
})

/**
 * 点源卡片 = 切源（AC2: 不打开任何弹窗）。
 * 同源重复点击不重拉（刷新语义由「重新拉取」承担）; 移动端点即进二级页。
 */
async function selectSource(s: LiveSourceManage): Promise<void> {
  if (selectedSourceId.value !== s.id) {
    selectedSourceId.value = s.id
    resetChannelView()
    await loadChannels(s.id)
  }
  if (isMobile.value) mChannelOpen.value = true
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const resp = await manageApi.live.listLiveSources()
    sources.value = resp.sources
    // 默认选中首源(原选中仍在列表则保持) —— 打开页面无需点击即显示频道(AC1)
    const keep =
      selectedSourceId.value !== null && resp.sources.some((s) => s.id === selectedSourceId.value)
    const nextId = keep ? selectedSourceId.value : (resp.sources[0]?.id ?? null)
    // 换了源就必须先清掉旧源的频道（含搜索/筛选/页码/失败态）。
    // 不清的话，新源拉取失败时会出现「标题是源 B、表格里是源 A 的频道」，
    // 而隐藏/改名会把 A 的 URL 配上 B 的 sourceId 写成脏覆盖层数据。
    if (nextId !== selectedSourceId.value) resetChannelView()
    selectedSourceId.value = nextId
    if (nextId === null) {
      resetChannelView()
      mChannelOpen.value = false
    } else {
      await loadChannels(nextId)
    }
    // 放在选中源拉完之后：loadCounts 会跳过选中源（它已由 loadChannels 填充+维护），
    // 先跑就会因为 selectedSourceId 尚未设定而把选中源也拉一遍（首屏双请求）。
    void loadCounts()
  } catch (e) {
    // 拦截器已 toast; 页面同时显示错误态(而非空态) + 重试
    error.value = e instanceof Error && e.message ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

/** 逐源预取频道数（编辑/启停后刷新）—— 并发 1 逐个拉，避免小机器一次性打满。
 * 停用源跳过：公开预览端点对停用源一律 404，白打请求还消耗 live 限流配额；
 * 端点语义限制——「拉取成功但 0 频道」与「拉取失败」在 200 空列表下无法区分，失败已单独显示。 */
/**
 * 预取各源的频道数（给源卡片）。
 *
 * 走**管理端**接口而不是公开的 previewChannels：
 *   - 公开端点是 30req/30s 的限流桶，而且和公开直播页共用一个桶——
 *     后台每刷新一次就打 N 次，会抢用户的配额（原代码的 F8 守卫就是为此）；
 *   - 管理端接口已有解析缓存（30min 正 / 5min 负），重复刷新不重复打上游。
 *
 * 口径与 syncCount 对齐：都数**未隐藏**的频道，否则卡片显示 1248、
 * 右栏列出 1260 行（含隐藏），看起来像数据错了。
 */
async function loadCounts(): Promise<void> {
  for (const s of sources.value) {
    if (s.state !== 0) continue // 停用源不预取（省一次请求，且卡片本就不显示数）
    if (s.id === selectedSourceId.value) continue // 选中源由 loadChannels 填充 + 维护
    try {
      const resp = await manageApi.live.listLiveChannels(s.id)
      channelCounts.value = {
        ...channelCounts.value,
        [s.id]: resp.channels.filter((c) => !c.hidden).length
      }
    } catch {
      channelCounts.value = { ...channelCounts.value, [s.id]: null }
    }
  }
}

/* ---------- 新增/编辑弹窗(函数化) ---------- */
async function openCreate(): Promise<void> {
  const payload = await openManageDialog<LiveSourceFormPayload>({
    title: '新增直播源',
    component: LiveSourceFormDialog,
    mobileMode: 'sheet'
  })
  if (!payload) return
  await load()
}

async function openEdit(s: LiveSourceManage): Promise<void> {
  const payload = await openManageDialog<LiveSourceFormPayload>({
    title: '编辑直播源',
    component: LiveSourceFormDialog,
    props: { initial: s },
    mobileMode: 'sheet'
  })
  if (!payload) return
  await load()
}

/** 源行级操作(停用/启用、删除)共享一实例: 互斥防重复提交 */
const { busy: rowBusy, run: runSource } = useAsyncAction()

/**
 * 重排直播源：按“当前表格顺序”整体重写 sort。
 *
 * 让后端收一串 id 而不是两行互换 sort：互换在并发/中途失败时会落下重复 sort，
 * 整串重写是幂等的（再点一次就对）。
 */
const isFirstRow = (row: LiveSourceRow): boolean => rows.value[0]?.id === row.id
const isLastRow = (row: LiveSourceRow): boolean => {
  const list = rows.value
  return list.length === 0 || list[list.length - 1]?.id === row.id
}

async function moveSource(row: LiveSourceRow, delta: number): Promise<void> {
  const list = [...rows.value]
  const from = list.findIndex((s) => s.id === row.id)
  const to = from + delta
  if (from < 0 || to < 0 || to >= list.length) return
  const [moved] = list.splice(from, 1)
  if (!moved) return
  list.splice(to, 0, moved)
  await runSource({
    action: () => manageApi.live.reorderLiveSources(list.map((s) => s.id), { silent: true }),
    successMsg: delta < 0 ? '已上移' : '已下移',
    after: () => load()
  })
}

async function toggleState(s: LiveSourceManage): Promise<void> {
  const next = s.state === 0 ? 1 : 0
  await runSource({
    action: () =>
      manageApi.live.updateLiveSource(
        s.id,
        {
          name: s.name,
          url: s.url,
          remark: s.remark,
          sort: s.sort,
          state: next,
          // 接口是「整体覆盖」语义：没回传的字段会被写回默认值。
          // 缺 kind 时后端按 m3u 校验地址 —— 咪咕源（url 存 vomsID 或空）一启用就报
          // 「直播源地址仅支持 http(s)」；缺 epgUrl 则会静默抹掉节目单地址。
          kind: s.kind,
          epgUrl: s.epgUrl
        },
        { silent: true }
      ),
    successMsg: next === 0 ? '已启用' : '已停用',
    after: () => load()
  })
}

async function remove(s: LiveSourceManage): Promise<void> {
  await runSource({
    confirm: {
      title: '确认删除直播源？',
      desc: `「${s.name}」删除后频道列表将一并失效。`,
      okText: '删除',
      danger: true
    },
    action: () => manageApi.live.deleteLiveSource(s.id, { silent: true }),
    successMsg: '已删除',
    after: () => load()
  })
}

/* ---------- 频道区（常驻右侧 / 移动端二级页） ---------- */
const chLoading = ref(false)
const chList = ref<LiveChannelManage[]>([])
/** 上游拉取失败（服务端 fetchFailed）: 表格区换成可恢复的错误块（AC8） */
const chFetchFailed = ref(false)
/** 用户点了「查看缓存数据」→ 收起错误块, 按已返回的数据展示 */
const chShowStale = ref(false)
const chShowFailBlock = computed(() => chFetchFailed.value && !chShowStale.value)
const chSearch = ref('')
/** 状态筛选: all=全部 / up=可用(alive≠false) / down=不可用(alive=false) / unprobed=未探测 */
const chFilterStatus = ref<'all' | 'up' | 'down' | 'unprobed' | 'unmapped'>('all')
const CH_STATUS_OPTIONS = [
  { value: 'all', label: '全部状态' },
  { value: 'up', label: '可用' },
  { value: 'down', label: '不可用' },
  { value: 'unprobed', label: '未探测' },
  { value: 'unmapped', label: '未译名' }
]
/** 分组单选（用户拍板 #2: chips 单选, 不做分组栏/多选）; 计数取全集, 不随状态筛选变（AC5） */
const CH_GROUP_ALL = '__all__'
const chGroup = ref<string>(CH_GROUP_ALL)
/** 自定义频道新增弹窗 */
const customOpen = ref(false)
const customForm = reactive({ name: '', groupName: '', url: '' })
/** 频道改名弹窗（解析频道 display_name 覆盖） */
const renameOpen = ref(false)
const renameTarget = ref<LiveChannelManage | null>(null)
const renameForm = reactive({ displayName: '' })

const chFiltered = computed(() => {
  const kw = chSearch.value.trim().toLowerCase()
  const status = chFilterStatus.value
  return chList.value.filter((c) => {
    if (status === 'up' && c.alive === false) return false
    if (status === 'down' && c.alive !== false) return false
    if (status === 'unprobed' && c.alive !== undefined) return false
    // 「未译名」：直播页会显示英文原名的那些频道（服务端 mapped=false）
    if (status === 'unmapped' && c.mapped !== false) return false
    if (!kw) return true
    return c.name.toLowerCase().includes(kw) || c.group.toLowerCase().includes(kw) || c.url.toLowerCase().includes(kw)
  })
})

/** 未译名条数（工具栏提示用，取全集不随筛选变） */
const chUnmappedCount = computed(() => chList.value.filter((c) => c.mapped === false).length)

/** 分组是 chips 上的第二层过滤（在 chFiltered 之上再收一层, 不改原搜索/状态口径） */
const chVisible = computed(() => {
  const g = chGroup.value
  if (g === CH_GROUP_ALL) return chFiltered.value
  return chFiltered.value.filter((c) => (c.group || '未分组') === g)
})

/** 分组 chips: 计数一律取全集 chList —— 状态筛选变化时计数不动（AC5） */
const chGroupChips = computed<Array<{ value: string; label: string; count: number }>>(() => {
  const map = new Map<string, number>()
  for (const c of chList.value) {
    const g = c.group || '未分组'
    map.set(g, (map.get(g) ?? 0) + 1)
  }
  return [
    { value: CH_GROUP_ALL, label: '全部', count: chList.value.length },
    ...[...map.entries()].map(([g, n]) => ({ value: g, label: g, count: n }))
  ]
})

/** chip 视觉走内联样式: theme.css 晚于 uno.css 加载, 同特异性会压掉工具类, 内联最稳 */
function chipStyle(value: string): Record<string, string> {
  const on = chGroup.value === value
  return {
    background: on ? 'var(--jc-brand-purple-soft)' : 'transparent',
    borderColor: on ? 'var(--jc-brand-purple-strong)' : 'var(--jc-border-default)',
    color: on ? 'var(--jc-text-primary)' : 'var(--jc-text-secondary)',
    fontWeight: on ? 'var(--jc-fw-semibold)' : 'var(--jc-fw-normal)'
  }
}

/** 频道列表前端分页：m3u 源动辄上千频道，整表渲染会卡死页面（先过滤再分页）
 * 分页条用 ManageTable 内置的 total/pageSize 形态, 切片仍走 useClientPagedList —— 全页只一套分页 */
const CH_PAGE_SIZE = 100
const { page: chPage, paged: chPaged } = useClientPagedList(chVisible, CH_PAGE_SIZE)
const chTotal = computed(() => chVisible.value.length)
watch([chSearch, chFilterStatus, chGroup], () => {
  chPage.value = 1
})

/** 序号: 按当前页起点连续编号（表格里没有 index 可用, 用 url 反查） */
const chNo = computed<Map<string, number>>(() => {
  const base = (chPage.value - 1) * CH_PAGE_SIZE
  const m = new Map<string, number>()
  chPaged.value.forEach((c, i) => m.set(c.url, base + i + 1))
  return m
})

/** 频道状态胶囊（隐藏 > 离线/跨域 > 可用 > 未探测） */
function chStatus(c: LiveChannelManage): { text: string; tone: string } {
  if (c.hidden) return { text: '已隐藏', tone: 'hide' }
  if (c.alive === false) return { text: '离线', tone: 'bad' }
  if (c.cors === false) return { text: '跨域受限', tone: 'bad' }
  if (c.alive === true && c.cors === true) return { text: '可用', tone: 'ok' }
  return { text: '未探测', tone: 'unk' }
}

/** 状态胶囊 title：服务端持久化的「最近一次探测时间」（让最新结果可追溯，无则不显示） */
function chStatusTitle(c: LiveChannelManage): string | undefined {
  return c.healthAt ? `最近探测：${formatDateTime(c.healthAt)}` : undefined
}

/** 列 key 与 #cell 分支比对（派生列 key 不在数据字段里, 直接比较会丢类型） */
function colIs(col: { key: string }, key: string): boolean {
  return col.key === key
}

const chColumns: Column<LiveChannelManage>[] = [
  { key: 'no', label: '#', width: '56px' },
  { key: 'status', label: '状态', width: '104px' },
  { key: 'name', label: '频道名' },
  { key: 'group', label: '分组', width: '128px' },
  { key: 'isCustom', label: '来源', width: '84px' }
]

/** 切源/重拉前复位频道区的筛选与失败态, 避免上一个源的状态残留 */
function resetChannelView(): void {
  chSearch.value = ''
  chFilterStatus.value = 'all'
  chGroup.value = CH_GROUP_ALL
  chPage.value = 1
  chShowStale.value = false
  chFetchFailed.value = false
  chList.value = []
}

/**
 * 拉某源频道。**带请求序号**: 快速连点两个源时, 旧响应回来不得覆盖新源（AC3）。
 *
 * 顺手维护源卡片上的频道数（口径：未隐藏数，与 syncCount 一致）。
 * 放在这里而不是让调用方补：首屏 load() / 切源 / 频道写操作后重拉都走这条，
 * 漏一处就会出现「加载中…」永远不消或卡片停在旧数字。
 */
let chSeq = 0
async function loadChannels(id: number): Promise<void> {
  const seq = ++chSeq
  chLoading.value = true
  try {
    const resp = await manageApi.live.listLiveChannels(id)
    if (seq !== chSeq) return // 已有更新的请求在途 → 本次结果作废
    chList.value = resp.channels
    chFetchFailed.value = resp.fetchFailed === true
    chShowStale.value = false
    channelCounts.value = {
      ...channelCounts.value,
      [id]: resp.channels.filter((c) => !c.hidden).length
    }
  } catch {
    // 拉取失败: 卡片上显「获取失败」而不是留一个陈旧的数字（除已被更新的请求接手）
    if (seq === chSeq) channelCounts.value = { ...channelCounts.value, [id]: null }
  } finally {
    if (seq === chSeq) chLoading.value = false
  }
}

/** 频道写操作后重拉 + 同步源卡片上的频道数（AC9: 频道数随隐藏/删除同步） */
async function reloadChannels(): Promise<void> {
  const id = selected.value?.id
  if (id === undefined) return
  await loadChannels(id)
  syncCount(id)
}

function syncCount(id: number): void {
  channelCounts.value = { ...channelCounts.value, [id]: chList.value.filter((c) => !c.hidden).length }
}

/** 已隐藏频道数（右栏文案用：解释「共 N 个」与卡片「未隐藏数」的差额） */
const chHiddenCount = computed(() => chList.value.filter((c) => c.hidden).length)

/** 频道操作(开关/改名/自定义/删除)共享一实例: 任一在途全部行按钮禁用, 防重复提交 */
const { busy: chBusy, run: runCh } = useAsyncAction()

/* ---------- 频道可访问性探测(端侧) ----------
 * 用本机浏览器网络逐个探测当前(过滤后)频道; 低频限流(固定小并发 + 请求间隔),
 * 避免瞬间大量连接被 IPTV 源站限流/封禁。结果写回行对象, 供角标渐进点亮。 */
const chProbing = ref(false)
const chProbeDone = ref(0)
const PROBE_CONCURRENCY = 3
const PROBE_TIMEOUT_MS = 6000
const PROBE_DELAY_MS = 150

async function probeChannels(): Promise<void> {
  if (chProbing.value) return
  const targets = chVisible.value.filter((c) => !!c.url)
  if (!targets.length) {
    toast('info', '没有可探测的频道')
    return
  }
  const byUrl = new Map(targets.map((c) => [c.url, c] as const))
  chProbing.value = true
  chProbeDone.value = 0
  try {
    const results = await probeLiveChannelsLimited(
      targets.map((c) => c.url),
      PROBE_CONCURRENCY,
      PROBE_TIMEOUT_MS,
      fetch,
      (r) => {
        const c = byUrl.get(r.url)
        if (c) {
          c.alive = r.alive
          c.cors = r.cors
        }
        chProbeDone.value++
      },
      PROBE_DELAY_MS
    )
    const ok = results.filter((r) => r.alive && r.cors).length
    // 上报到服务端（Redis 持久化）：刷新/重进页面仍能看到最新探测结果（只留最新一次）
    await reportHealth(results)
    toast('success', `探测完成：${results.length} 个频道，可用 ${ok} 个`)
  } finally {
    chProbing.value = false
  }
}

/** 上报端侧探测结果到服务端（失败不打断展示：本地行对象已写回） */
async function reportHealth(
  results: ReadonlyArray<{ url: string; alive: boolean; cors: boolean }>
): Promise<void> {
  const id = selectedSourceId.value
  if (id == null || !results.length) return
  try {
    await manageApi.live.reportLiveChannelHealth(id, results, { silent: true })
  } catch {
    /* 上报失败不阻断：本地内存结果已展示 */
  }
}

/* ---------- 一键隐藏不可用频道 ----------
 * 基于探测结果(alive===false)批量隐藏：**一次批量接口**提交 urls（不再逐条打接口）。
 * 语义：解析频道=覆盖层置 hidden（可逆）、自定义频道同样只隐藏不删除。 */
const chHideDone = ref(0)
const unavailableCount = computed(
  () => chVisible.value.filter((c) => c.alive === false && !c.hidden).length
)

async function hideUnavailable(): Promise<void> {
  if (!selected.value) return
  const targets = chVisible.value.filter((c) => c.alive === false && !c.hidden)
  if (!targets.length) return
  chHideDone.value = 0
  await runCh({
    confirm: {
      title: `隐藏 ${targets.length} 个不可用频道？`,
      desc: '把探测判定为「离线」的频道从公开列表隐藏（可逆：列表里点「显示」还原；自定义频道同样只隐藏、不删除）。',
      okText: '一键隐藏'
    },
    action: async () => {
      const res = await manageApi.live.hideLiveChannelsBatch(
        selected.value!.id,
        targets.map((c) => c.url),
        true,
        { silent: true }
      )
      targets.forEach((c) => {
        c.hidden = true
      })
      chHideDone.value = res.affected ?? targets.length
    },
    successMsg: `已隐藏 ${targets.length} 个不可用频道`,
    after: () => reloadChannels()
  })
}

/** 单频道探源：只探这一条（低频单请求），结果写回该行 */
async function probeOne(c: LiveChannelManage): Promise<void> {
  if (!c.url || chProbing.value) return
  const results = await probeLiveChannelsLimited([c.url], 1, PROBE_TIMEOUT_MS, fetch, undefined, 0)
  const r = results[0]
  if (!r) return
  c.alive = r.alive
  c.cors = r.cors
  await reportHealth([r])
}

/** 按源重新拉取频道：服务端清缓存重抓；内容有更新的隐藏频道自动恢复显示（咪咕源无此按钮） */
async function refreshChannels(): Promise<void> {
  if (!selected.value) return
  await runCh({
    confirm: {
      title: '重新拉取该源的频道数据？',
      desc: '会重新抓取该源的 m3u 并解析：内容有更新的隐藏频道会自动恢复显示。',
      okText: '重新拉取'
    },
    action: async () => {
      const res = await manageApi.live.refreshLiveChannels(selected.value!.id, { silent: true })
      // 区分三种结果：以前失败与「真的 0 频道」都是 total=0，一律说「共 0 个频道」，
      // 用户会以为是源空了，实际可能只是源站超时。
      if (res.fetchFailed) {
        toast('error', '重新拉取失败（源超时或不可达），已保留现有频道数据')
      } else if (res.total === 0) {
        toast('info', '该源本次解析到 0 个频道，已保留现有数据')
      } else {
        toast('success', `已重新拉取：共 ${res.total} 个频道，恢复显示 ${res.restored} 个`)
      }
    },
    after: () => reloadChannels()
  })
}

/** 开关：解析频道与自定义频道都走 upsert（hidden 翻转，其余字段保留） */
async function toggleChannel(c: LiveChannelManage): Promise<void> {
  if (!selected.value) return
  await runCh({
    action: async () => {
      await manageApi.live.upsertLiveChannel(
        {
          sourceId: selected.value!.id,
          url: c.url,
          name: c.isCustom ? c.name : undefined,
          groupName: c.isCustom ? c.group : undefined,
          hidden: !c.hidden,
          displayName: c.isCustom ? undefined : overrideForRow(c)
        },
        { silent: true }
      )
      c.hidden = !c.hidden
      toast('success', c.hidden ? '已隐藏' : '已显示')
    },
    // 计数本地同步（AC9）: 不改源不用再打一轮预览接口
    after: () => syncCount(selected.value!.id)
  })
}

/**
 * 整行覆盖回传的 displayName —— **只回传人工覆盖值**，不回传生效名。
 *
 * 为什么：隐藏开关是整行覆盖语义，服务端无条件写 display_name。
 * 若回传生效名（可能只是内置表默认值），隐藏一次就把默认名固化成覆盖值，
 * 之后改内置表对该频道不生效（线上 source 1 曾因此积到 90 条）。
 *
 * 旧服务端（无 displayNameOverride / defaultName）回退旧行为：
 * 此时两字段均 undefined，只能原样回传 —— 至少不丢人工改名。
 */
function overrideForRow(c: LiveChannelManage): string {
  if (c.displayNameOverride !== undefined) return c.displayNameOverride
  if (c.defaultName && c.displayName === c.defaultName) return '' // 生效名 == 默认名则视为未覆盖
  return c.displayName || ''
}

/** 改名（解析频道：display_name 覆盖; 自定义频道：直接改 name） */
function openRename(c: LiveChannelManage): void {
  renameTarget.value = c
  renameForm.displayName = c.isCustom ? c.name : c.displayName || c.name
  renameOpen.value = true
}

async function saveRename(): Promise<void> {
  if (!selected.value || !renameTarget.value) return
  const name = renameForm.displayName.trim()
  const target = renameTarget.value
  const isCustom = target.isCustom
  if (isCustom && !name) {
    toast('warning', '自定义频道名不能为空')
    return
  }
  await runCh({
    action: () =>
      manageApi.live.upsertLiveChannel(
        {
          sourceId: selected.value!.id,
          url: target.url,
          // upsert 是整行覆盖写：必须带回当前 hidden，否则改名会把已隐藏频道重置为显示
          hidden: target.hidden,
          // 自定义频道没有 displayName 语义（服务端要求 name 必填），改名走 name；
          // groupName 一并带回，避免整行覆盖把分组清空。
          name: isCustom ? name : undefined,
          groupName: isCustom ? target.group : undefined,
          // 改回内置表默认名 = 清除人工覆盖（回落到表，而不是把默认名固化成覆盖值）
          displayName: isCustom ? undefined : (name === (target.defaultName ?? '') ? '' : name)
        },
        { silent: true }
      ),
    successMsg: isCustom ? '频道名已保存' : '显示名已保存',
    after: () => {
      renameOpen.value = false
      return reloadChannels()
    }
  })
}

/** 自定义频道新增 */
function openCustom(): void {
  customForm.name = ''
  customForm.groupName = ''
  customForm.url = ''
  customOpen.value = true
}

async function saveCustom(): Promise<void> {
  if (!selected.value) return
  if (!customForm.name.trim() || !customForm.url.trim()) {
    toast('warning', '频道名与地址必填')
    return
  }
  const lu = customForm.url.trim().toLowerCase()
  if (!lu.startsWith('http://') && !lu.startsWith('https://')) {
    toast('warning', '地址需以 http(s):// 开头')
    return
  }
  await runCh({
    action: () =>
      manageApi.live.upsertLiveChannel(
        {
          sourceId: selected.value!.id,
          url: customForm.url.trim(),
          name: customForm.name.trim(),
          groupName: customForm.groupName.trim()
        },
        { silent: true }
      ),
    successMsg: '自定义频道已添加',
    after: () => {
      customOpen.value = false
      return reloadChannels()
    }
  })
}

/** 删除频道：自定义物理删 / 解析频道置 hidden（服务端自动分流） */
async function removeChannel(c: LiveChannelManage): Promise<void> {
  if (!selected.value) return
  await runCh({
    confirm: {
      title: c.isCustom ? '确认删除自定义频道？' : '确认移除该频道？',
      desc: c.isCustom ? `「${c.name}」将被物理删除。` : `「${c.name}」将从列表移除（解析频道=置为隐藏，源重解析后仍保持隐藏）。`,
      okText: c.isCustom ? '删除' : '移除',
      danger: true
    },
    action: () => manageApi.live.deleteLiveChannel(selected.value!.id, c.url, { silent: true }),
    successMsg: '已删除',
    after: () => reloadChannels()
  })
}

onMounted(async () => {
  await Promise.all([load(), loadLiveNav()])
})
</script>

<template>
  <div class="jc-livemgr flex flex-1 min-h-0 flex-col">
    <header class="jc-livemgr__head shrink-0">
      <div>
        <h1 class="text-2xl font-[var(--jc-fw-semibold)]">直播源</h1>
        <p class="jc-livemgr__desc">维护直播页的 m3u 播放列表源；保存/停用后公开频道列表立即刷新。</p>
      </div>
      <div class="flex items-center gap-[var(--jc-space-3)]">
        <label class="jc-livemgr__toggle-label" :title="`直播顶栏入口${liveNavOn ? '（已开）' : '（已关）'}: 仅控制 web 顶部导航是否显示「直播」; 侧边栏固定显示, 不受此开关控制`">
          <span class="jc-livemgr__toggle-state" :class="{ 'jc-livemgr__toggle-state--on': liveNavOn }">
            {{ liveNavOn ? '顶栏显示' : '顶栏隐藏' }}
          </span>
          <ManageSwitch
            :model-value="liveNavOn"
            :disabled="loading"
            @update:model-value="toggleLiveNav"
          />
        </label>
        <ManageButton variant="gradient" @click="openCreate">
          <BaseIcon name="plus" size="16px" />
          新增直播源
        </ManageButton>
      </div>
    </header>

    <!-- 加载失败错误态: 收口 ManageErrorState plain 形态(§6 组合组件), 视觉沿用原 jc-livemgr__error -->
    <ManageErrorState
      v-if="error"
      variant="plain"
      title="直播源加载失败"
      :description="error"
      @retry="load"
    />

    <div
      v-else
      class="jc-livemgr__body"
      :class="{ 'jc-livemgr__body--mobile': isMobile, 'jc-livemgr__body--strip': isTablet }"
    >
      <!-- ================= 源栏（桌面/平板） ================= -->
      <aside
        v-if="!isMobile"
        class="jc-livemgr__srcpane"
        :class="{ 'jc-livemgr__srcpane--strip': isTablet }"
      >
        <div class="jc-livemgr__srcpane-head">
          <span class="jc-livemgr__srcpane-title">直播源<em>{{ sources.length }}</em></span>
        </div>
        <div class="jc-livemgr__srcpane-search">
          <ManageInput v-model="srcSearch" placeholder="搜索源名称/地址" size="sm" />
        </div>
        <div class="jc-livemgr__srclist">
          <BaseSkeleton v-if="loading && !sources.length" variant="rect" class="jc-livemgr__srcloading" />
          <template v-else-if="sources.length">
            <div
              v-for="s in filteredSources"
              :key="s.id"
              class="jc-srccard"
              :class="{ 'is-sel': s.id === selectedSourceId, 'is-dim': s.state !== 0 }"
              role="option"
              :aria-selected="s.id === selectedSourceId"
              tabindex="0"
              data-focusable="true"
              @click="selectSource(s)"
              @keydown.enter.prevent="selectSource(s)"
              @keydown.space.prevent="selectSource(s)"
            >
              <div class="jc-srccard__line1">
                <span class="jc-dot" :class="`is-${dotState(s)}`" />
                <span class="jc-srccard__name">{{ s.name }}</span>
                <span class="jc-livemgr__badge" :class="s.kind === 1 ? 'is-migu' : 'is-m3u'">{{ s.kindText }}</span>
                <span class="jc-livemgr__badge" :class="s.state === 0 ? 'is-on' : 'is-off'">
                  {{ s.state === 0 ? '启用中' : '已停用' }}
                </span>
              </div>
              <div class="jc-srccard__line2">
                <span>{{ s.channelCountText }}</span>
                <span v-if="s.failStreak > 0" class="jc-srccard__fail">· 拉取失败</span>
                <span class="jc-srccard__updated">· 更新 {{ s.updatedText }}</span>
              </div>
            </div>
            <p v-if="!filteredSources.length" class="jc-livemgr__srcempty">无匹配直播源</p>
          </template>
          <BaseEmpty
            v-else
            hide-icon
            description="还没有直播源，点击右上角「新增直播源」添加第一个。"
          />
        </div>
      </aside>

      <!-- ================= 移动端一级：源卡片列表 ================= -->
      <div v-if="isMobile && !mChannelOpen" class="jc-livemgr__moblist">
        <div class="jc-livemgr__srcpane-head">
          <span class="jc-livemgr__srcpane-title">直播源<em>{{ sources.length }}</em></span>
        </div>
        <div class="jc-livemgr__srcpane-search">
          <ManageInput v-model="srcSearch" placeholder="搜索源名称/地址" />
        </div>
        <div class="jc-livemgr__moblist-body">
          <BaseSkeleton v-if="loading && !sources.length" variant="rect" class="jc-livemgr__srcloading" />
          <template v-else-if="sources.length">
            <div
              v-for="s in filteredSources"
              :key="s.id"
              class="jc-mobsrc"
              tabindex="0"
              data-focusable="true"
              @click="selectSource(s)"
              @keydown.enter.prevent="selectSource(s)"
            >
              <div class="jc-mobsrc__top">
                <span class="jc-dot" :class="`is-${dotState(s)}`" />
                <span class="jc-srccard__name">{{ s.name }}</span>
                <span class="jc-livemgr__badge" :class="s.kind === 1 ? 'is-migu' : 'is-m3u'">{{ s.kindText }}</span>
                <span class="jc-livemgr__badge" :class="s.state === 0 ? 'is-on' : 'is-off'">
                  {{ s.state === 0 ? '启用中' : '已停用' }}
                </span>
              </div>
              <div class="jc-srccard__line2">
                <span>{{ s.channelCountText }}</span>
                <span v-if="s.failStreak > 0" class="jc-srccard__fail">· 拉取失败</span>
                <span class="jc-srccard__updated">· 更新 {{ s.updatedText }}</span>
              </div>
              <div class="jc-mobsrc__ops" @click.stop>
                <ManageButton variant="ghost" size="sm" :disabled="rowBusy || isFirstRow(s)" @click="moveSource(s, -1)">上移</ManageButton>
                <ManageButton variant="ghost" size="sm" :disabled="rowBusy || isLastRow(s)" @click="moveSource(s, 1)">下移</ManageButton>
                <ManageButton
                  v-if="s.failStreak > 0"
                  variant="outline"
                  size="sm"
                  :loading="resetting[s.id]"
                  @click="resetHealth(s)"
                >恢复</ManageButton>
                <ManageButton variant="ghost" size="sm" @click="openEdit(s)">编辑</ManageButton>
                <ManageButton variant="ghost" size="sm" :disabled="rowBusy" @click="toggleState(s)">
                  {{ s.state === 0 ? '停用' : '启用' }}
                </ManageButton>
                <ManageButton variant="ghost" size="sm" class="jc-livemgr__danger" :disabled="rowBusy" @click="remove(s)">
                  删除
                </ManageButton>
              </div>
            </div>
            <p v-if="!filteredSources.length" class="jc-livemgr__srcempty">无匹配直播源</p>
          </template>
          <BaseEmpty
            v-else
            hide-icon
            description="还没有直播源，点击右上角「新增直播源」添加第一个。"
          />
        </div>
      </div>

      <!-- ================= 频道区（桌面常驻 / 移动端二级页） ================= -->
      <section v-else class="jc-livemgr__detail">
        <!-- 移动端二级: 返回 + 源名 -->
        <header v-if="isMobile" class="jc-livemgr__mhead">
          <ManageButton variant="ghost" size="sm" @click="mChannelOpen = false">返回</ManageButton>
          <div class="jc-livemgr__mhead-title">
            <span class="jc-livemgr__mhead-name">{{ selected?.name ?? '' }}</span>
            <!-- 与桌面详情头同一套口径: 频道数 + 节目单来源（用户要求详情补 EPG, 移动端同为详情头） -->
            <span class="jc-livemgr__mhead-meta">
              {{ selected ? selected.channelCountText : '' }}
              <template v-if="selected"> · 节目单 {{ selected.epgSourceText }}</template>
            </span>
          </div>
        </header>

        <!-- 详情头（桌面/平板）: 源名 + 状态/类型徽标 + 地址 + 操作组 -->
        <div v-else-if="selected" class="jc-livemgr__dhead">
          <div class="jc-livemgr__dhead-top">
            <div class="jc-livemgr__dhead-title">
              <span class="jc-livemgr__dhead-name">{{ selected.name }}</span>
              <span class="jc-livemgr__badge" :class="selected.state === 0 ? 'is-on' : 'is-off'">
                {{ selected.state === 0 ? '启用中' : '已停用' }}
              </span>
              <span class="jc-livemgr__badge" :class="selected.kind === 1 ? 'is-migu' : 'is-m3u'">
                {{ selected.kindText }}
              </span>
            </div>
            <div class="jc-livemgr__dhead-actions">
              <ManageButton variant="ghost" size="sm" :disabled="rowBusy || isFirstRow(selected)" @click="moveSource(selected, -1)">上移</ManageButton>
              <ManageButton variant="ghost" size="sm" :disabled="rowBusy || isLastRow(selected)" @click="moveSource(selected, 1)">下移</ManageButton>
              <ManageButton variant="ghost" size="sm" @click="openEdit(selected)">编辑</ManageButton>
              <ManageButton
                v-if="selected.kind !== 1"
                variant="outline"
                size="sm"
                :disabled="chBusy"
                @click="refreshChannels"
              >重新拉取</ManageButton>
              <ManageButton
                v-if="selected.failStreak > 0"
                variant="outline"
                size="sm"
                :loading="resetting[selected.id]"
                @click="resetHealth(selected)"
              >恢复</ManageButton>
              <ManageButton variant="ghost" size="sm" :disabled="rowBusy" @click="toggleState(selected)">
                {{ selected.state === 0 ? '停用' : '启用' }}
              </ManageButton>
              <ManageButton variant="ghost" size="sm" class="jc-livemgr__danger" :disabled="rowBusy" @click="remove(selected)">
                删除
              </ManageButton>
            </div>
          </div>
          <p class="jc-livemgr__dhead-url" :title="selected.urlText">{{ selected.urlText }}</p>
          <div class="jc-livemgr__dhead-meta">
            <span><span class="jc-livemgr__meta-k">频道</span> {{ selected.channelCountText }}</span>
            <span class="jc-livemgr__sep" />
            <span><span class="jc-livemgr__meta-k">节目单</span> {{ selected.epgSourceText }}</span>
            <span class="jc-livemgr__sep" />
            <span><span class="jc-livemgr__meta-k">健康</span> {{ selected.healthText }}</span>
            <template v-if="selected.remark">
              <span class="jc-livemgr__sep" />
              <span><span class="jc-livemgr__meta-k">备注</span> {{ selected.remark }}</span>
            </template>
          </div>
        </div>

        <BaseEmpty
          v-if="!selected"
          hide-icon
          description="还没有直播源，点击右上角「新增直播源」添加第一个。"
        />
        <template v-else>
          <!-- 工具栏: 搜索 / 状态筛选 / 批量动作 -->
          <div class="jc-chmgr__toolbar">
            <ManageInput v-model="chSearch" placeholder="搜索频道名/分组/地址" class="jc-chmgr__search" />
            <div class="w-[150px] shrink-0">
              <!-- 工具栏行不标 size: 随标准档, 与同行归一后的 default 按钮同高(B5 size 归一) -->
              <ManageSelect v-model="chFilterStatus" :options="CH_STATUS_OPTIONS" aria-label="状态筛选" />
            </div>
            <div class="jc-chmgr__spacer" />
            <!-- 未译名提示：点一下即切到该筛选。没有它就得靠人扫列表发现英文名 -->
            <button
              v-if="chUnmappedCount > 0"
              type="button"
              class="jc-chmgr__unmapped"
              :class="{ 'is-active': chFilterStatus === 'unmapped' }"
              :title="'这些频道没有中文名，直播页显示英文原名。点此只看它们'"
              @click="chFilterStatus = chFilterStatus === 'unmapped' ? 'all' : 'unmapped'"
            >未译名 {{ chUnmappedCount }}</button>
            <ManageButton variant="outline" @click="openCustom">
              <BaseIcon name="plus" size="14px" />
              添加自定义频道
            </ManageButton>
            <!--
              探测/隐藏对咪咕源不适用：频道是 migu://<pid> 虚拟地址，探了必得 alive=false
              （utils/live.ts 的 migu 分支），而「隐藏不可用」会把**整个源**一次隐藏。
              单行探测已排除咪咕，工具栏这两处以前漏了。
            -->
            <ManageButton
              v-if="selected.kind !== 1"
              variant="outline"
              :loading="chProbing"
              :disabled="chProbing"
              @click="probeChannels"
            >
              <BaseIcon name="magic" size="14px" />
              探测可访问性
            </ManageButton>
            <ManageButton
              v-if="selected.kind !== 1"
              variant="outline"
              :disabled="chBusy || chProbing || unavailableCount === 0"
              @click="hideUnavailable"
            >
              <BaseIcon name="eye-off" size="14px" />
              隐藏不可用 ({{ unavailableCount }})
            </ManageButton>
          </div>

          <!-- 分组 chips: 单选, 计数取全集 -->
          <div class="jc-chmgr__chips" role="group" aria-label="分组筛选">
            <ManageButton
              v-for="g in chGroupChips"
              :key="g.value"
              variant="ghost"
              size="sm"
              round
              class="jc-chip"
              :style="chipStyle(g.value)"
              :aria-pressed="chGroup === g.value"
              @click="chGroup = g.value"
            >
              {{ g.label }}<span class="jc-chip__n">{{ g.count }}</span>
            </ManageButton>
          </div>

          <p class="jc-chmgr__hint">
            <!--
              口径必须写清：卡片/详情头的「N 个频道」是**未隐藏**数，而这里列的是
              含隐藏的全集 —— 不注明就会像数据错（卡片 1248 / 这里 1259）。
            -->
            共 {{ chList.length }} 个频道<template v-if="chHiddenCount > 0">（含 {{ chHiddenCount }} 个已隐藏）</template>。
            <template v-if="chFetchFailed && chShowStale">本次拉取失败，以下为已返回的数据（可能不完整），可点「重试」或「重新拉取」。</template>
            <template v-else-if="chProbing">
              正在用本机网络探测 {{ chProbeDone }}/{{ chVisible.length }}（限流 {{ PROBE_CONCURRENCY }} 并发 · 每个间隔 {{ PROBE_DELAY_MS }}ms，避免被源站屏蔽）…
            </template>
            <template v-else-if="chBusy && chHideDone > 0">正在隐藏不可用频道 {{ chHideDone }} 个…</template>
            <template v-else>先点「探测可访问性」判活，再「隐藏不可用」一键隐藏离线频道（均可逆）。</template>
          </p>

          <!-- 拉取失败: 表格区换成可恢复的错误块, 分页收起（AC8） -->
          <div v-if="chShowFailBlock" class="jc-chmgr__fail">
            <ManageErrorState
              variant="plain"
              title="频道列表拉取失败"
              description="本次从上游拉取频道失败（超时或不可达）。可重试，或先按已返回的数据核对。"
              retry-label="重试"
              @retry="reloadChannels"
            />
            <div class="jc-chmgr__fail-alt">
              <ManageButton variant="ghost" size="sm" @click="chShowStale = true">查看缓存数据</ManageButton>
            </div>
          </div>

          <ManageTable
            v-else
            :columns="chColumns"
            :rows="chPaged"
            row-key="url"
            :loading="chLoading"
            empty="无匹配频道"
            actions-width="230px"
            :total="chTotal"
            :current="chPage"
            :page-size="CH_PAGE_SIZE"
            @update:current="chPage = $event"
          >
            <template #cell="{ row, col }">
              <span v-if="colIs(col, 'no')" class="jc-chmgr__no">{{ chNo.get(row.url) ?? '' }}</span>
              <span
                v-else-if="colIs(col, 'status')"
                class="jc-chmgr__pill"
                :class="`is-${chStatus(row).tone}`"
                :title="chStatusTitle(row)"
              >
                {{ chStatus(row).text }}
              </span>
              <div v-else-if="colIs(col, 'name')" class="min-w-0">
                <span class="jc-chmgr__nm" :class="{ 'is-hidden': row.hidden }">{{ row.displayName || row.name }}</span>
                <!--
                  未译名：直播页会显示英文原名。标记 + tvg-id 并列，让运维一眼知道
                  「这条没中文名」且能直接选中 tvg-id 粘进 channel_cn_names.go。
                  以前没有这个标记，英文名混在列表里分不清是上游新增还是表漏了。
                -->
                <span
                  v-if="row.mapped === false"
                  class="jc-chmgr__en"
                  :title="`尚未映射中文名，直播页显示英文原名。tvg-id: ${row.tvgId || '（上游未给）'}`"
                >EN</span>
                <span v-if="row.displayName && row.displayName !== row.name" class="jc-chmgr__raw">原名：{{ row.name }}</span>
                <span
                  v-else-if="row.mapped === false && row.tvgId"
                  class="jc-chmgr__raw jc-chmgr__tvgid"
                  title="复制这段 tvg-id，加进 server/internal/live/channel_cn_names.go"
                >{{ row.tvgId }}</span>
              </div>
              <span v-else-if="colIs(col, 'group')" class="text-secondary text-xs">{{ row.group || '未分组' }}</span>
              <span
                v-else-if="colIs(col, 'isCustom')"
                class="jc-chmgr__pill"
                :class="row.isCustom ? 'is-purple' : 'is-unk'"
              >{{ row.isCustom ? '自定义' : '解析' }}</span>
              <span v-else>{{ row[col.key] }}</span>
            </template>

            <template #actions="{ row }">
              <div class="flex gap-[var(--jc-space-1)] justify-end flex-wrap">
                <ManageButton v-if="selected.kind !== 1" variant="ghost" size="sm" :disabled="chProbing" @click="probeOne(row)">探测</ManageButton>
                <ManageButton variant="ghost" size="sm" :disabled="chBusy" @click="toggleChannel(row)">
                  {{ row.hidden ? '显示' : '隐藏' }}
                </ManageButton>
                <ManageButton variant="ghost" size="sm" :disabled="chBusy" @click="openRename(row)">改名</ManageButton>
                <ManageButton variant="ghost" size="sm" class="jc-livemgr__danger" :disabled="chBusy" @click="removeChannel(row)">
                  移除
                </ManageButton>
              </div>
            </template>

            <!-- 移动端卡片: 无「探测」(用户拍板 #3: 移动端不做逐个探测) -->
            <template #mobile-card="{ row }">
              <div class="flex flex-col gap-[var(--jc-space-2)]">
                <div class="flex items-center gap-[var(--jc-space-2)] flex-wrap">
                  <span class="jc-chmgr__pill" :class="`is-${chStatus(row).tone}`" :title="chStatusTitle(row)">
                    {{ chStatus(row).text }}
                  </span>
                  <span class="jc-chmgr__nm" :class="{ 'is-hidden': row.hidden }">{{ row.displayName || row.name }}</span>
                  <span class="jc-chmgr__pill" :class="row.isCustom ? 'is-purple' : 'is-unk'">
                    {{ row.isCustom ? '自定义' : '解析' }}
                  </span>
                </div>
                <div class="flex items-center gap-[var(--jc-space-2)] flex-wrap text-xs text-secondary">
                  <span>{{ row.group || '未分组' }}</span>
                  <span class="truncate">{{ row.url }}</span>
                </div>
                <div class="flex gap-[var(--jc-space-2)] flex-wrap justify-end border-t border-subtle pt-[var(--jc-space-2)]">
                  <ManageButton variant="ghost" size="sm" :disabled="chBusy" @click="toggleChannel(row)">
                    {{ row.hidden ? '显示' : '隐藏' }}
                  </ManageButton>
                  <ManageButton variant="ghost" size="sm" :disabled="chBusy" @click="openRename(row)">改名</ManageButton>
                  <ManageButton variant="ghost" size="sm" class="jc-livemgr__danger" :disabled="chBusy" @click="removeChannel(row)">
                    移除
                  </ManageButton>
                </div>
              </div>
            </template>
          </ManageTable>
        </template>
      </section>
    </div>

    <!-- 自定义频道新增(一次性内联小弹窗 → 组件式 ManageSheet) -->
    <ManageSheet v-model="customOpen" title="添加自定义频道" width="480px">
      <div class="flex flex-col gap-[var(--jc-space-3)]">
        <ManageFormField label="频道名" required>
          <ManageInput v-model="customForm.name" placeholder="如：CCTV-1 综合" :maxlength="255" />
        </ManageFormField>
        <ManageFormField label="分组" hint="留空归入「自定义」">
          <ManageInput v-model="customForm.groupName" placeholder="如：央视" :maxlength="128" />
        </ManageFormField>
        <ManageFormField label="播放地址" required>
          <ManageInput v-model="customForm.url" placeholder="http(s):// 的 m3u8 / ts 流地址" :maxlength="1024" />
        </ManageFormField>
      </div>
      <template #footer>
        <ManageButton variant="ghost" @click="customOpen = false">取消</ManageButton>
        <ManageButton variant="gradient" :loading="chBusy" @click="saveCustom">添加</ManageButton>
      </template>
    </ManageSheet>

    <!-- 频道改名（解析频道 display_name 覆盖; 自定义频道改 name） -->
    <ManageSheet
      v-model="renameOpen"
      :title="renameTarget?.isCustom ? `改名 · ${renameTarget?.name ?? ''}` : `显示名 · ${renameTarget?.name ?? ''}`"
      width="420px"
    >
      <div class="flex flex-col gap-[var(--jc-space-3)]">
        <ManageFormField
          :label="renameTarget?.isCustom ? '频道名' : '显示名'"
          :hint="renameTarget?.isCustom ? '' : '留空 = 恢复解析名'"
          :required="renameTarget?.isCustom"
        >
          <ManageInput v-model="renameForm.displayName" :maxlength="255" />
        </ManageFormField>
      </div>
      <template #footer>
        <ManageButton variant="ghost" @click="renameOpen = false">取消</ManageButton>
        <ManageButton variant="gradient" :loading="chBusy" @click="saveRename">保存</ManageButton>
      </template>
    </ManageSheet>
  </div>
</template>

<style scoped>
.jc-livemgr__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--jc-space-4);
  margin-bottom: var(--jc-space-5);
}
.jc-livemgr__desc {
  margin-top: 4px;
  font-size: var(--jc-fs-sm);
  color: var(--jc-text-secondary);
}
/* 加载失败错误块样式已收口 ManageErrorState plain 形态(§6 组合组件) */
.jc-livemgr__danger {
  color: var(--jc-danger, var(--jc-danger));
}

/* ---------- 两栏骨架: 左源栏 260px 固定 + 右频道区吃满 ---------- */
.jc-livemgr__body {
  display: flex;
  flex: 1 1 auto;
  gap: var(--jc-space-4);
  min-height: 0;
  align-items: stretch;
}
.jc-livemgr__body--mobile,
.jc-livemgr__body--strip {
  flex-direction: column;
}
.jc-livemgr__srcpane {
  display: flex;
  flex: 0 0 260px;
  width: 260px;
  min-height: 0;
  flex-direction: column;
  overflow: hidden;
  background-color: var(--jc-bg-surface);
  border-radius: var(--jc-radius-lg);
  box-shadow: var(--jc-shadow-md);
}
/* 平板 768–1023 退化: 源栏 → 顶部横向选择条(频道区独占整宽) */
.jc-livemgr__srcpane--strip {
  flex: 0 0 auto;
  width: 100%;
}
.jc-livemgr__srcpane--strip .jc-livemgr__srclist {
  flex-direction: row;
  overflow-x: auto;
  overflow-y: hidden;
  padding-bottom: var(--jc-space-2);
}
.jc-livemgr__srcpane--strip .jc-srccard {
  flex: 0 0 200px;
}
.jc-livemgr__srcpane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--jc-space-3) var(--jc-space-3) var(--jc-space-2);
}
.jc-livemgr__srcpane-title {
  font-size: var(--jc-fs-xs);
  font-weight: var(--jc-fw-semibold);
  letter-spacing: 0.06em;
  color: var(--jc-text-muted);
}
.jc-livemgr__srcpane-title em {
  margin-left: 4px;
  font-style: normal;
  font-weight: var(--jc-fw-normal);
  color: var(--jc-text-secondary);
}
.jc-livemgr__srcpane-search {
  padding: 0 var(--jc-space-3) var(--jc-space-2);
}
.jc-livemgr__srclist {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  gap: 4px;
  overflow-y: auto;
  padding: 0 var(--jc-space-2) var(--jc-space-2);
}
.jc-livemgr__srcloading {
  height: 120px;
  margin: var(--jc-space-2);
}
.jc-livemgr__srcempty {
  padding: var(--jc-space-4) var(--jc-space-2);
  font-size: var(--jc-fs-xs);
  text-align: center;
  color: var(--jc-text-secondary);
}

/* ---------- 源卡片 ---------- */
.jc-srccard {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 9px 10px 9px 11px;
  border: 1px solid transparent;
  border-radius: var(--jc-radius-md);
  cursor: pointer;
  transition: background-color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-srccard:hover {
  background-color: var(--jc-bg-elevated);
}
/* 选中态: 左 2.5px 渐变竖条 + 浅紫底 */
.jc-srccard.is-sel {
  background-color: var(--jc-brand-purple-soft);
  border-color: var(--jc-brand-purple-strong);
}
.jc-srccard.is-sel::before {
  content: '';
  position: absolute;
  top: 9px;
  bottom: 9px;
  left: 0;
  width: 2.5px;
  border-radius: 2px;
  background-image: var(--jc-brand-gradient);
}
.jc-srccard.is-dim .jc-srccard__name {
  color: var(--jc-text-muted);
}
.jc-srccard__line1 {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.jc-srccard__name {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  font-size: var(--jc-fs-sm);
  font-weight: var(--jc-fw-medium);
  color: var(--jc-text-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jc-srccard__line2 {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  font-size: 11px;
  color: var(--jc-text-muted);
}
.jc-srccard__updated {
  color: var(--jc-text-muted);
  opacity: 0.85;
  white-space: nowrap;
}
.jc-srccard__fail {
  color: var(--jc-danger, var(--jc-danger));
}
.jc-dot {
  flex: 0 0 auto;
  width: 6px;
  height: 6px;
  border-radius: 50%;
}
.jc-dot.is-ok {
  background-color: var(--jc-success);
  box-shadow: 0 0 0 2px var(--jc-success-soft);
}
.jc-dot.is-warn {
  background-color: var(--jc-warning);
  box-shadow: 0 0 0 2px var(--jc-warning-soft);
}
.jc-dot.is-off {
  background-color: var(--jc-text-disabled, var(--jc-text-disabled));
}
.jc-livemgr__badge {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: var(--jc-fs-xs);
  white-space: nowrap;
}
.jc-livemgr__badge.is-on {
  color: var(--jc-success);
  background-color: var(--jc-success-soft);
}
.jc-livemgr__badge.is-off {
  color: var(--jc-text-secondary);
  background-color: var(--jc-bg-active);
}
.jc-livemgr__badge.is-migu {
  color: var(--jc-brand-cyan, var(--jc-brand-cyan));
  background-color: var(--jc-brand-cyan-soft);
}
.jc-livemgr__badge.is-m3u {
  color: var(--jc-text-muted);
  background-color: var(--jc-bg-hover);
}

/* ---------- 移动端一级: 源卡片 ---------- */
.jc-livemgr__moblist {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
}
.jc-livemgr__moblist-body {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  gap: var(--jc-space-2);
  overflow-y: auto;
  padding: 0 var(--jc-space-2) var(--jc-space-2);
}
.jc-mobsrc {
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-2);
  padding: var(--jc-space-3);
  border: 1px solid var(--jc-border-subtle);
  border-radius: var(--jc-radius-lg);
  background-color: var(--jc-bg-surface);
}
.jc-mobsrc__top {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  min-width: 0;
}
.jc-mobsrc__ops {
  display: flex;
  gap: var(--jc-space-1);
  flex-wrap: wrap;
  justify-content: flex-end;
  padding-top: var(--jc-space-2);
  border-top: 1px solid var(--jc-border-subtle);
}

/* ---------- 频道区 ---------- */
.jc-livemgr__detail {
  display: flex;
  flex: 1 1 auto;
  min-width: 0;
  min-height: 0;
  flex-direction: column;
  gap: var(--jc-space-3);
}
.jc-livemgr__dhead {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: var(--jc-space-2);
  padding: var(--jc-space-3) var(--jc-space-5);
  border-radius: var(--jc-radius-lg);
  background-color: var(--jc-bg-surface);
  box-shadow: var(--jc-shadow-md);
}
.jc-livemgr__dhead-top {
  display: flex;
  align-items: flex-start;
  gap: var(--jc-space-3);
  flex-wrap: wrap;
}
.jc-livemgr__dhead-title {
  display: flex;
  align-items: center;
  gap: var(--jc-space-2);
  min-width: 0;
  flex-wrap: wrap;
}
.jc-livemgr__dhead-name {
  overflow: hidden;
  font-size: var(--jc-fs-lg);
  font-weight: var(--jc-fw-semibold);
  color: var(--jc-text-primary);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jc-livemgr__dhead-actions {
  display: flex;
  gap: var(--jc-space-1);
  flex-wrap: wrap;
  justify-content: flex-end;
  margin-left: auto;
}
.jc-livemgr__dhead-url {
  overflow: hidden;
  font-family: var(--jc-font-mono, 'JetBrains Mono', Consolas, monospace);
  font-size: 11.5px;
  color: var(--jc-text-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jc-livemgr__dhead-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: var(--jc-text-secondary);
}
.jc-livemgr__meta-k {
  color: var(--jc-text-muted);
}
.jc-livemgr__sep {
  width: 1px;
  height: 10px;
  background-color: var(--jc-border-default);
}
.jc-livemgr__mhead {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: var(--jc-space-2);
  padding: var(--jc-space-2) 0;
  border-bottom: 1px solid var(--jc-border-subtle);
}
.jc-livemgr__mhead-title {
  display: flex;
  min-width: 0;
  flex-direction: column;
}
.jc-livemgr__mhead-name {
  overflow: hidden;
  font-size: var(--jc-fs-sm);
  font-weight: var(--jc-fw-semibold);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jc-livemgr__mhead-meta {
  font-size: 11px;
  color: var(--jc-text-muted);
}

/* ---------- 直播顶栏开关(000038) ---------- */
.jc-livemgr__toggle-label {
  display: inline-flex;
  align-items: center;
  gap: var(--jc-space-2);
  cursor: pointer;
  font-size: var(--jc-fs-sm);
}
.jc-livemgr__toggle-state {
  color: var(--jc-text-muted);
  min-width: 3.6em;
  text-align: right;
  user-select: none;
}
.jc-livemgr__toggle-state--on {
  color: var(--jc-brand-purple);
  font-weight: var(--jc-fw-medium);
}

/* ---------- 频道工具栏 / chips / 表格单元 ---------- */
.jc-chmgr__toolbar {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--jc-space-2);
}
.jc-chmgr__spacer {
  flex: 1 1 auto;
}
.jc-chmgr__search {
  flex: 1 1 200px;
}
.jc-chmgr__chips {
  display: flex;
  flex: 0 0 auto;
  gap: 6px;
  flex-wrap: wrap;
  align-items: center;
}
.jc-chip {
  border: 1px solid transparent;
}
.jc-chip__n {
  margin-left: 5px;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  opacity: 0.8;
}
.jc-chmgr__hint {
  flex: 0 0 auto;
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-secondary);
}
.jc-chmgr__fail {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  align-items: center;
  gap: var(--jc-space-2);
}
.jc-chmgr__fail-alt {
  display: flex;
  justify-content: center;
}
.jc-chmgr__no {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
  font-variant-numeric: tabular-nums;
}
.jc-chmgr__nm {
  display: block;
  overflow: hidden;
  font-weight: var(--jc-fw-medium);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jc-chmgr__nm.is-hidden {
  color: var(--jc-text-muted);
  text-decoration: line-through;
}
.jc-chmgr__raw {
  display: block;
  font-size: 11px;
  color: var(--jc-text-muted);
}
.jc-chmgr__pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  white-space: nowrap;
}
.jc-chmgr__pill.is-ok {
  color: var(--jc-success);
  background-color: var(--jc-success-soft);
}
.jc-chmgr__pill.is-bad {
  color: var(--jc-danger);
  background-color: var(--jc-danger-soft);
}
.jc-chmgr__pill.is-unk {
  color: var(--jc-text-muted);
  background-color: var(--jc-bg-hover);
}
.jc-chmgr__pill.is-hide {
  color: var(--jc-text-disabled, var(--jc-text-disabled));
  background-color: var(--jc-bg-hover);
}
.jc-chmgr__pill.is-purple {
  color: var(--jc-brand-purple);
  background-color: var(--jc-brand-purple-soft);
}

/* 「未译名」标记：名字旁的 EN 小徽标 */
.jc-chmgr__en {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 5px;
  border: 1px solid var(--jc-warning);
  border-radius: 4px;
  font-size: 10px;
  line-height: 1.4;
  letter-spacing: 0.04em;
  color: var(--jc-warning);
  vertical-align: 1px;
  cursor: help;
}

/* 未译名行的 tvg-id：可选中复制，字体用等宽避免 0/O 看错 */
.jc-chmgr__tvgid {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  word-break: break-all;
}

/* 工具栏「未译名 N」：一个开关，点了只看未译名 */
.jc-chmgr__unmapped {
  flex: 0 0 auto;
  padding: 4px 10px;
  border: 1px solid var(--jc-warning);
  border-radius: 999px;
  background-color: var(--jc-warning-soft);
  font-size: 12px;
  color: var(--jc-warning);
  white-space: nowrap;
  cursor: pointer;
  transition: background-color var(--jc-dur-fast, 0.14s);
}
.jc-chmgr__unmapped:hover {
  background-color: var(--jc-warning-soft);
}
.jc-chmgr__unmapped.is-active {
  border-color: var(--jc-warning);
  background-color: var(--jc-warning-soft);
}
</style>
