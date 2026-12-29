<script setup lang="ts">
import { computed, h, onBeforeUnmount, onMounted, onUnmounted, reactive, ref } from 'vue'
import { manageApi } from '@/api'
import type { CollectSource } from '@/types/manage'
import type { SourceHealthRow } from '@/api/manage/collect'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import type { StatusMap } from '@/components/manage/StatusTag.vue'
import StatusTag from '@/components/manage/StatusTag.vue'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageTabs from '@/components/manage/ManageTabs.vue'
import type { TabItem } from '@/components/manage/ManageTabs.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import ManageSheet from '@/components/manage/ManageSheet.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import { confirm } from '@/composables/useConfirm'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { measureLine, speedLabel } from '@/composables/usePlaySpeedTest'
import { toast } from '@/api/http'
import { formatDateTime } from '@/utils/format'

// 启停状态列: 布尔状态 → StatusTag 词汇表
const SOURCE_STATE_MAP: StatusMap = {
  true: { label: '启用', variant: 'success' },
  false: { label: '停用', variant: 'default' }
}

const rows = ref<CollectSource[]>([])
const loading = ref(true)
const loadError = ref('') // 列表加载失败: 明确报错+重试, 不伪装成"暂无采集源"

// ---- 健康度 / 测速 (持久化, 含自动停采) ----
// 测速拆两类: 测采集(服务端打采集 API, 取中位延时与成功概率) / 测播放(浏览器端直连 CDN 计时)。
const health = reactive<Record<string, SourceHealthRow>>({})
const testingId = ref('') // 正在「测采集」的源 id
const testingPlayId = ref('') // 正在「测播放」的源 id
const testingAll = ref(false)
const testingPlayAll = ref(false)
const sortMode = ref<'default' | 'api' | 'play'>('default')

const hasAnyHealth = computed(() => Object.keys(health).length > 0)

type Badge = { variant: 'success' | 'warning' | 'danger' | 'default'; label: string; title: string }
const badges = computed<Record<string, Badge>>(() => {
  const m: Record<string, Badge> = {}
  for (const id in health) {
    const h = health[id]
    if (!h) continue
    const when = h.checkedAt ? new Date(h.checkedAt).toLocaleString() : '未检测'
    const totalTxt = h.total > 0 ? String(h.total) : (h.films > 0 ? `≈${h.films}` : '?')
    const cnt = `采${h.collected}/${totalTxt}片`
    const detail = [
      h.message,
      `已采集 ${h.collected} / 目录 ${h.total} 片`,
      `采集 ${h.latencyMs > 0 ? `${h.latencyMs}ms` : '未测'}`,
      `播放 ${h.playLatencyWeb > 0 ? speedLabel(h.playLatencyWeb) : '未测'}`,
      ...(h.p90Samples > 0 && h.p90Ms > 0 ? [`P90 ${speedLabel(h.p90Ms)}（近30天 ${h.p90Samples} 次）`] : []),
      ...(h.dominantResolution ? [`主分辨率 ${h.dominantResolution}`] : []),
      ...(h.tier && TIER_INFO[h.tier] ? [`档位 ${TIER_INFO[h.tier]!.label}`] : []),
      `成功 ${h.okCount}/${h.probes}`,
      when
    ].join(' · ')
    if (h.suppressed || h.status === 'down') {
      m[id] = { variant: 'danger', label: `已停采 · ${cnt}`, title: detail }
    } else if (h.status === 'degraded') {
      m[id] = { variant: 'warning', label: `降级${h.consecutiveFails}× · ${cnt}`, title: detail }
    } else if (h.status === 'healthy') {
      m[id] = { variant: 'success', label: `${cnt}`, title: detail }
    } else {
      // 未测速也展示已采集数(collected 不依赖测速)
      m[id] = { variant: 'default', label: h.collected > 0 ? cnt : '未测', title: `已采集 ${h.collected} 片 · 尚未测速` }
    }
  }
  return m
})

// 健康度汇总（按列表行遍历: health 里可能有已删源的幽灵条目, 不能按 health 键数）
// 各档互斥、合计 = 全部（2026-12-29）: 「停用」优先 —— 手动停用的源（视图模型 state=false,
// 后端列 state=1）一律归「停用」,
// 不再同时算进「健康」或「已停采」; 它是否被健康检查自动停采看该行「采集片数」列的徽标。
const healthSummary = computed(() => {
  let healthy = 0
  let degraded = 0
  let down = 0
  let untested = 0
  let disabled = 0
  for (const r of rows.value) {
    if (!r.state) {
      disabled++
      continue
    }
    const h = health[r.id]
    if (!h) {
      untested++
      continue
    }
    if (h.suppressed || h.status === 'down') down++
    else if (h.status === 'degraded') degraded++
    else if (h.status === 'healthy') healthy++
    else untested++
  }
  return { healthy, degraded, down, untested, disabled }
})

// ---- 健康状态筛选（2026-12-18：原页头「健康/降级/已停采/未测」汇总挪进表格工具栏，做成可点的筛选 chip）----
// disabled 档（2026-12-29 新增）: 手动停用的源（视图模型 state=false / 后端 state=1）——
// 被自动停采的源停用后也在这一档,
// 因为它可能又被巡检测通（suppressed 清零）而掉出「已停采」。
type HealthFilter = 'all' | 'healthy' | 'degraded' | 'down' | 'untested' | 'disabled'
const healthFilter = ref<HealthFilter>('all')

/** 单源档位（与 healthSummary 同口径、互斥: 停用 > 已停采 > 降级 > 健康 > 未测） */
function healthStateOf(row: CollectSource): Exclude<HealthFilter, 'all'> {
  if (!row.state) return 'disabled'
  const h = health[row.id]
  if (!h) return 'untested'
  if (h.suppressed || h.status === 'down') return 'down'
  if (h.status === 'degraded') return 'degraded'
  if (h.status === 'healthy') return 'healthy'
  return 'untested'
}

/** 工具栏筛选 chip 的页签（0 计数的档位不渲染；当前选中档即使归零也保留，避免筛选态凭空消失） */
const healthTabs = computed<TabItem<HealthFilter>[]>(() => {
  const s = healthSummary.value
  const tabs: TabItem<HealthFilter>[] = [{ value: 'all', label: '全部', count: rows.value.length }]
  const add = (value: HealthFilter, label: string, count: number): void => {
    if (count > 0 || healthFilter.value === value) tabs.push({ value, label, count })
  }
  add('healthy', '健康', s.healthy)
  add('degraded', '降级', s.degraded)
  add('down', '已停采', s.down)
  add('disabled', '停用', s.disabled)
  add('untested', '未测', s.untested)
  return tabs
})

// 建议主站: 健康源里目录最全的那个(资源最全)
const recommendedMasterId = computed(() => {
  let best = ''
  let bestTotal = -1
  for (const id in health) {
    const h = health[id]
    if (!h || h.status !== 'healthy') continue
    if (h.total > bestTotal) {
      bestTotal = h.total
      best = id
    }
  }
  return best
})

// 排序: 默认 / 按采集延时(服务端 API) / 按播放延时(浏览器端), 未测的排末尾
const displayRows = computed<CollectSource[]>(() => {
  const base =
    healthFilter.value === 'all'
      ? rows.value
      : rows.value.filter((r) => healthStateOf(r) === healthFilter.value)
  if (sortMode.value === 'default') return base
  const rank = (id: string): number => {
    const h = health[id]
    if (!h) return Number.MAX_SAFE_INTEGER
    if (sortMode.value === 'api') return h.latencyMs > 0 ? h.latencyMs : Number.MAX_SAFE_INTEGER
    return h.playLatencyWeb > 0 ? h.playLatencyWeb : Number.MAX_SAFE_INTEGER
  }
  return [...base].sort((a, b) => rank(a.id) - rank(b.id))
})

const SORT_LABELS: Record<typeof sortMode.value, string> = {
  default: '默认排序',
  api: '按采集延时',
  play: '按播放延时'
}
function cycleSort(): void {
  sortMode.value = sortMode.value === 'default' ? 'api' : sortMode.value === 'api' ? 'play' : 'default'
}

async function loadHealth(): Promise<void> {
  try {
    const list = await manageApi.collect.health()
    // 按返回 list 整体重建: 此前只增不删, 已删源/被 GC 的健康条目会残留,
    // 汇总计数把幽灵条目算进去(untested 甚至被挤成负数)
    const next: Record<string, SourceHealthRow> = {}
    for (const r of list ?? []) next[r.id] = r
    Object.keys(health).forEach((k) => {
      if (!(k in next)) delete health[k]
    })
    Object.assign(health, next)
  } catch {
    /* 忽略, 面板降级为无数据 */
  }
}

// 「测采集」: 服务端打采集 API(3 次探测取中位), 写健康度
async function runApiTest(row: CollectSource): Promise<void> {
  testingId.value = row.id
  try {
    // silent: http 拦截器对非 silent 写操作自动弹"操作成功", 会与本页具体文案叠两条
    const res = await manageApi.collect.test(row.id, { silent: true })
    await loadHealth()
    toast('success', `「${row.name}」采集 ${res.latencyMs > 0 ? `${res.latencyMs}ms` : '失败'} · ${res.message}`)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '测速失败')
  } finally {
    testingId.value = ''
  }
}

// 「测播放」: 浏览器端直连 CDN 计时(视频加载速度), 结果回传落库
async function runPlayTest(row: CollectSource): Promise<void> {
  testingPlayId.value = row.id
  try {
    // 后端每次实时探测取新鲜样本(存量样本可能已下线, 造成假阴性), 探测失败才回退存量
    const sample = await manageApi.collect.sampleM3u8(row.id)
    if (!sample) {
      toast('warning', `「${row.name}」拿不到样本 m3u8, 请先确认测采集通过`)
      return
    }
    const ms = await measureLine(sample)
    if (ms < 0) {
      toast('error', `「${row.name}」播放测速失败: 无可用分片`)
      return
    }
    await manageApi.collect.recordPlayLatency(row.id, ms, { silent: true })
    await loadHealth()
    toast('success', `「${row.name}」播放测速 ${speedLabel(ms)}`)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '播放测速失败')
  } finally {
    testingPlayId.value = ''
  }
}

// 「全部测采集」: 并发测全部源(含停用), 完成后按采集延时排序
async function runApiTestAll(): Promise<void> {
  testingAll.value = true
  try {
    const list = await manageApi.collect.testAll({ silent: true })
    await loadHealth()
    sortMode.value = 'api'
    toast('success', `采集测速完成: ${list.filter((r) => r.ok).length}/${list.length} 可用`)
  } catch (e: unknown) {
    toast('error', e instanceof Error ? e.message : '批量测速失败')
  } finally {
    testingAll.value = false
  }
}

// 「全部测播放」: 浏览器端逐源测(限并发 3, 样本 m3u8 优先用已存, 缺失时现取)
async function runPlayTestAll(): Promise<void> {
  if (testingPlayAll.value || !rows.value.length) return
  testingPlayAll.value = true
  let okCount = 0
  const CONCURRENCY = 3
  const queue = [...rows.value]
  async function worker(): Promise<void> {
    while (queue.length) {
      const row = queue.shift()
      if (!row) return
      try {
        const sample = await manageApi.collect.sampleM3u8(row.id)
        if (!sample) continue
        const ms = await measureLine(sample)
        if (ms < 0) continue
        await manageApi.collect.recordPlayLatency(row.id, ms, { silent: true })
        okCount++
      } catch {
        /* 单源失败不影响其余 */
      }
    }
  }
  try {
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, queue.length) }, worker))
    await loadHealth()
    sortMode.value = 'play'
    toast('success', `播放测速完成: ${okCount}/${rows.value.length} 成功`)
  } finally {
    testingPlayAll.value = false
  }
}
const dialogOpen = ref(false)
const submitting = ref(false)
const editing = ref<CollectSource | null>(null)
// 表单保存失败的弹窗内联错误(与重置库存弹窗的 resetError 同款)
const formError = ref('')

// 重置库存 dialog
const resetDialogOpen = ref(false)
const resetKey = ref('')
const resetSubmitting = ref(false)
const resetError = ref('')

// 采集时长 (小时) 选择, 24h / 7d / 30d / 全量
const spiderHours = ref<number>(24)
const HOURS_OPTIONS = [
  { value: 24, label: '近 24 小时' },
  { value: 24 * 7, label: '近 7 天' },
  { value: 24 * 30, label: '近 30 天' },
  { value: -1, label: '全量' }
]

// 表单下拉选项(value 保数字类型, ManageSelect 按原类型 emit)
const RESULT_MODEL_OPTIONS = [
  { value: 0, label: 'JSON' },
  { value: 1, label: 'XML' }
]
const GRADE_OPTIONS = [
  { value: 0, label: '主站' },
  { value: 1, label: '附属' }
]
const COLLECT_TYPE_OPTIONS = [
  { value: 0, label: '视频' },
  { value: 1, label: '文章' },
  { value: 2, label: '演员' },
  { value: 3, label: '角色' },
  { value: 4, label: '网站' }
]

// siteUrl/label 在 CollectSource 上可选, 表单里恒有值 → 收窄为必有字符串(ManageInput 需要)
const form = reactive<CollectSource & { siteUrl: string; label: string }>({
  id: '',
  name: '',
  uri: '',
  siteUrl: '',
  label: '',
  resultModel: 0,
  grade: 1,
  syncPictures: false,
  collectType: 0,
  state: true,
  interval: 0,
  updatedAt: 0
})

// 新增源默认值: 附属站 + 采集间隔 3000ms
const DEFAULT_INTERVAL = 3000

// 采集片数 / 标签 / 测速 为派生列, 无对应 CollectSource 字段 —— Column.key 已放宽为 string,
// 直接声明派生列并用 render 内联渲染(替代旧 sentinel key + #cell 字符串匹配 + as 断言 hack)。
// 名称列保留 #cell 插槽(富链接内容), 状态列 render 走 StatusTag。
// 测速 2026-12-29 拆列: 采集延时(服务端打 API) / 播放测速(最近一次 + 近 30 天 P90 同列) /
// 档位(档位 + 主分辨率) —— 原来一列挤着 5 个标签。
const columns: Column<CollectSource>[] = [
  { key: 'name', label: '名称' },
  {
    key: 'label',
    label: '标签',
    width: '100px',
    render: (row) =>
      row.label
        ? h(
            BaseTag,
            { variant: 'purple', size: 'xs', title: `标签（线路说明）: ${row.label}` },
            () => row.label
          )
        : h('span', { class: 'text-muted' }, '—')
  },
  {
    key: 'collected',
    label: '采集片数',
    width: '120px',
    render: (row) => {
      const hr = health[row.id]
      const title = badges.value[row.id]?.title
      const children = [
        h('span', { class: 'font-[var(--jc-font-mono)] text-sm', title }, collectedText(row.id))
      ]
      if (hr?.suppressed || hr?.status === 'down') {
        children.push(h(BaseTag, { variant: 'danger', size: 'xs', title }, () => '已停采'))
      } else if (hr?.status === 'degraded') {
        children.push(
          h(BaseTag, { variant: 'warning', size: 'xs', title }, () => `降级${hr.consecutiveFails}×`)
        )
      }
      return h('div', { class: 'flex items-center gap-[var(--jc-space-1)] flex-wrap' }, children)
    }
  },
  {
    key: 'apiLat',
    label: '采集延时',
    width: '100px',
    render: (row) => latTag(apiLatInfo(row.id))
  },
  {
    key: 'playLat',
    label: '播放测速',
    width: '150px',
    // 同一列两枚: 最近一次浏览器测播放（playLatencyWeb） + 近 30 天播放侧样本的 P90。
    // 样本少（≤10 条）时 P90 的最近秩正好取到最大值，看起来会跟「最近一次」一样，属正常。
    render: (row) => {
      const last = playLatInfo(row.id)
      const p90 = p90LatInfo(row.id)
      if (!last && !p90) return h('span', { class: 'text-muted' }, '—')
      const children = []
      if (last) children.push(latTag(last))
      if (p90) {
        children.push(
          h(BaseTag, { variant: p90.variant, size: 'xs', title: p90.title }, () => `P90 ${p90.text}`)
        )
      }
      return h('div', { class: 'flex items-center gap-[var(--jc-space-1)] flex-wrap' }, children)
    }
  },
  {
    key: 'tier',
    label: '档位',
    width: '150px',
    render: (row) => {
      const tier = tierInfo(row.id)
      const res = resInfo(row.id)
      if (!tier && !res) return h('span', { class: 'text-muted' }, '—')
      const children = []
      if (tier) {
        children.push(
          h(BaseTag, { variant: tier.variant, size: 'xs', title: tier.title }, () => tier.text)
        )
      }
      if (res) {
        children.push(
          h(BaseTag, { variant: 'default', size: 'xs', title: res.title }, () => res.text)
        )
      }
      return h('div', { class: 'flex items-center gap-[var(--jc-space-1)] flex-wrap' }, children)
    }
  },
  {
    key: 'state',
    label: '状态',
    width: '80px',
    align: 'center',
    render: (row) => h(StatusTag, { value: row.state, map: SOURCE_STATE_MAP })
  },
  {
    key: 'updatedAt',
    label: '更新时间',
    width: '160px',
    render: (row) => h('span', { class: 'text-sm text-[var(--jc-text-secondary)]' }, formatDateTime(row.updatedAt))
  }
]

// 测速单元格: 有值渲染标签, 无值占位「—」（不再靠「有没有标签」判断列宽）
function latTag(info: { text: string; variant: LatVariant; title: string } | null) {
  if (!info || info.text === '—') return h('span', { class: 'text-muted' }, '—')
  return h(BaseTag, { variant: info.variant, size: 'xs', title: info.title }, () => info.text)
}

// 采集片数文案: 已采 / 总(目录)
function collectedText(id: string): string {
  const h = health[id]
  if (!h) return '—'
  const totalTxt = h.total > 0 ? String(h.total) : (h.films > 0 ? `≈${h.films}` : '?')
  return `${h.collected}/${totalTxt}`
}

type LatVariant = 'success' | 'warning' | 'danger' | 'default'

// 「采集」列: 服务端打采集 API 的延时
function apiLatInfo(id: string): { text: string; variant: LatVariant; title: string } | null {
  const h = health[id]
  if (!h) return null
  const api = h.latencyMs > 0 ? h.latencyMs : 0
  const when = h.apiCheckedAt ? new Date(h.apiCheckedAt).toLocaleString() : ''
  const title = `服务端采集 API 延时 · ${when}`
  if (h.suppressed || h.status === 'down') return { text: '不可达', variant: 'danger', title }
  if (api > 0) {
    return {
      text: `${api}ms`,
      variant: h.status === 'degraded' ? 'warning' : 'success',
      title
    }
  }
  return null
}

// 播放侧测速的显示阈值（2026-12-29 随测速口径重标定）：值是「每 5 秒内容下载耗时 ms」
//   ≤ GOOD（≥2 倍余量，与档位「优选」同门槛）→ 绿；> POOR（追不上实时播放）→ 红；之间黄。
const SPEED_GOOD_MS = 2500
const SPEED_POOR_MS = 5000

function speedVariant(per5sMs: number): LatVariant {
  if (per5sMs <= SPEED_GOOD_MS) return 'success'
  return per5sMs > SPEED_POOR_MS ? 'danger' : 'warning'
}

// 「播放」列: 浏览器端直连 CDN 的测播放（每 5 秒内容下载耗时，真实用户网络）
function playLatInfo(id: string): { text: string; variant: LatVariant; title: string } | null {
  const h = health[id]
  if (!h || !(h.playLatencyWeb > 0)) return null
  const when = h.playCheckedAt ? new Date(h.playCheckedAt).toLocaleString() : ''
  return {
    text: speedLabel(h.playLatencyWeb),
    variant: speedVariant(h.playLatencyWeb),
    title: `最近一次浏览器端测播放 · 每 5 秒内容下载耗时 · ${when}`
  }
}

// 「P90」标记: 近 30 天播放侧测速样本(浏览器测播放 / 安卓播放器源测速)的 P90。
// 无样本不渲染(不占位假 0); 阈值同播放列。
function p90LatInfo(id: string): { text: string; variant: LatVariant; title: string } | null {
  const h = health[id]
  if (!h || !(h.p90Samples > 0) || !(h.p90Ms > 0)) return null
  const res = h.dominantResolution ? ` · 主分辨率 ${h.dominantResolution}` : ''
  return {
    text: speedLabel(h.p90Ms),
    variant: speedVariant(h.p90Ms),
    title:
      `近30天 ${h.p90Samples} 次播放侧测速（浏览器测播放 + 安卓播放器测速）的 P90 · 每 5 秒内容下载耗时` +
      `${h.p90Samples <= 10 ? ' · 样本 ≤10 时 P90 即最大值' : ''}${res}`
  }
}

const TIER_INFO: Record<string, { label: string; variant: LatVariant; desc: string }> = {
  preferred: { label: '优选', variant: 'success', desc: '优选（自动切源只在优选源）' },
  normal: { label: '普通', variant: 'default', desc: '普通' },
  poor: { label: '较差', variant: 'danger', desc: '较差' },
  unknown: { label: '未评', variant: 'default', desc: '未评（播放侧样本不足 5 条）' }
}

// 「分辨率」标记（2026-12-25 用户要求: 源列表也显示分辨率）: 近30天 app 测速的主分辨率; 空不占位
function resInfo(id: string): { text: string; title: string } | null {
  const h = health[id]
  if (!h || !h.dominantResolution) return null
  return { text: h.dominantResolution, title: `主分辨率（近30天测速样本里出现最多）· ${h.dominantResolution}` }
}

// 「档位」标记: 近30天播放侧 P90 + 主分辨率评定（服务端 sourceTierOf）; 无 tier 字段/空 → 不占位
function tierInfo(id: string): { text: string; variant: LatVariant; title: string } | null {
  const h = health[id]
  if (!h || !h.tier) return null
  const t = TIER_INFO[h.tier]
  if (!t) return null
  return {
    text: t.label,
    variant: t.variant,
    title: `${t.desc} · P90 ${h.p90Ms || 0}ms · 主分辨率 ${h.dominantResolution || '未知'} · 样本 ${h.p90Samples}`
  }
}

// 「播放延时」列: 端侧过滤已下线, 保留采集/播放两列测速供源站质量评估
// 「广告过滤」列: 已随服务端代理/中转下线移除 (2026-10-28)

async function load(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    const resp = await manageApi.collect.list()
    rows.value = Array.isArray(resp) ? resp : []
  } catch (e: unknown) {
    // 失败明确报错并可重试: 此前无 catch, 加载失败复位居 rows 为空,
    // ManageTable 空态"暂无采集源, 点击右上角新增"把故障伪装成空库
    loadError.value = e instanceof Error ? e.message : '加载采集源失败'
  } finally {
    loading.value = false
  }
}

function resetForm(): void {
  form.id = ''
  form.name = ''
  form.uri = ''
  form.siteUrl = ''
  form.label = ''
  form.resultModel = 0
  form.grade = 1
  form.syncPictures = false
  form.collectType = 0
  form.state = true
  form.interval = 0
}

function openAdd(): void {
  editing.value = null
  resetForm()
  // 新增源默认: 附属站 + 采集间隔 3000ms (编辑时仍用源自身值)
  form.interval = DEFAULT_INTERVAL
  formError.value = ''
  dialogOpen.value = true
}

function openEdit(row: CollectSource): void {
  editing.value = row
  // 深拷贝，防止表单编辑直接污染列表 row
  Object.assign(form, { ...row })
  // 旧数据可能无 siteUrl / label 字段, 归一为字符串
  form.siteUrl = row.siteUrl ?? ''
  form.label = row.label ?? ''
  formError.value = ''
  dialogOpen.value = true
}

// 资源站 id 规则 —— 与后端 manage_service.collectSourceIDRe 保持一致。
// id 是主键且被播放源/失败台账/健康表以字符串引用(无外键), 落库后不可改。
const SOURCE_ID_RE = /^[a-z][a-z0-9_]{1,31}$/
const SITE_URL_RE = /^https?:\/\/\S+$/
// 采集 URI 与站点网址同一规则: 必须 http(s):// 完整链接
const SOURCE_URI_RE = /^https?:\/\/\S+$/

// 校验 + 保存; 返回是否成功(失败已在弹窗内联/toast 提示)
async function saveForm(): Promise<boolean> {
  formError.value = ''
  if (!SOURCE_ID_RE.test(form.id.trim())) {
    formError.value = '资源站标识不合法：小写字母开头，仅小写字母/数字/下划线，2~32 字符'
    return false
  }
  form.id = form.id.trim()
  // 名称/采集 URI 表单标注 required, 服务端 UpsertSource 亦不查非空 —— 前置守住,
  // 否则空 uri 源落库后采集探测必失败(且第二个空 uri 会被 ExistsByUri 误判成冲突)
  if (!form.name.trim()) {
    formError.value = '请填写名称'
    return false
  }
  form.name = form.name.trim()
  const uri = form.uri.trim()
  if (!uri || !SOURCE_URI_RE.test(uri)) {
    formError.value = '采集 URI 需为 http(s):// 开头的完整链接'
    return false
  }
  form.uri = uri
  const siteUrl = (form.siteUrl ?? '').trim()
  if (siteUrl && !SITE_URL_RE.test(siteUrl)) {
    formError.value = '站点网址需为 http(s):// 开头的完整链接, 或留空'
    return false
  }
  form.siteUrl = siteUrl
  // 标签（线路说明）: 去空白后最多 32 字(与后端 sourceLabelMaxLen 对齐)
  form.label = (form.label ?? '').trim()
  if ([...form.label].length > 32) {
    formError.value = '标签最长 32 字'
    return false
  }
  // 多主站防护: 服务端不校验 grade=0 唯一, 误设双主站后两个都因主站禁删而卡死
  if (form.grade === 0) {
    const currentMaster = rows.value.find((r) => r.grade === 0 && r.id !== form.id)
    if (currentMaster) {
      const ok = await confirm({
        title: '确认再设一个主站？',
        desc: `「${currentMaster.name}」已是主站。主站并非唯一，实际主站由排序内定，且主站不可删除 —— 请确认是否继续。`,
        okText: '仍然保存'
      })
      if (!ok) return false
    }
  }
  submitting.value = true
  try {
    if (editing.value) await manageApi.collect.update({ ...form })
    else await manageApi.collect.add({ ...form })
    dialogOpen.value = false
    await load()
    await loadHealth() // 新增/编辑后健康面板同步(新源出现/主站变更影响汇总)
    return true
  } catch (e: unknown) {
    // 弹窗内联展示服务端错误(如"该采集 URI 已被其他源使用"),
    // 此前无 catch, ApiError 上抛成未处理 rejection 且弹窗无法就地显示
    formError.value = e instanceof Error ? e.message : '保存失败'
    return false
  } finally {
    submitting.value = false
  }
}

async function submit(): Promise<void> {
  await saveForm()
}

// 保存并立即测采集(弹窗里的「立即测速」): 落库成功后马上跑服务端采集测速
async function submitAndTest(): Promise<void> {
  const saved = await saveForm()
  if (!saved) return
  const row = rows.value.find((r) => r.id === form.id)
  if (row) await runApiTest(row)
}

// 行级 in-flight 标记: 启停/采集请求期间禁用该行按钮, 防连点翻转状态或重复触发任务
// (写操作的确认/toast/重载由 useAsyncAction 单点负责, 写请求 silent 不与拦截器叠提示)
const busyId = ref('')
const { run } = useAsyncAction()

async function toggleState(row: CollectSource): Promise<void> {
  if (busyId.value) return
  busyId.value = row.id
  await run({
    action: async () => {
      // 列表接口可能未返回完整字段，先用 find 拉全量再翻转 state
      const full = (await manageApi.collect.find(row.id).catch(() => row)) ?? row
      await manageApi.collect.change({ ...full, state: !full.state }, { silent: true })
    },
    after: async () => {
      await load()
      await loadHealth()
    }
  })
  busyId.value = ''
}

async function remove(row: CollectSource): Promise<void> {
  await run({
    confirm: {
      title: '确认删除采集源？',
      desc: `「${row.name}」删除后不可恢复`,
      okText: '删除',
      danger: true
    },
    action: () => manageApi.collect.remove(row.id, { silent: true }),
    after: () => {
      // 同步清掉该源的健康条目: 此前只 load 不清 health, 幽灵条目残留进汇总计数
      delete health[row.id]
      return Promise.all([load(), loadHealth()]).then(() => undefined)
    }
  })
}

async function startSpider(row: CollectSource): Promise<void> {
  if (busyId.value || !row.state) return // 停用源服务端必拒(400), 直接置灰禁点
  busyId.value = row.id
  const hours = spiderHours.value
  const label = HOURS_OPTIONS.find(o => o.value === hours)?.label ?? `${hours}h`
  await run({
    action: () =>
      manageApi.collect.startSpider({ id: row.id, ids: [], time: hours, batch: false }, { silent: true }),
    successMsg: `已触发「${row.name}」${label} 采集任务`
  })
  busyId.value = ''
}

function openReset(): void {
  resetKey.value = ''
  resetError.value = ''
  resetDialogOpen.value = true
}

// ---- 按源清空数据（危险操作：输入资源站标识二次确认，交互与「重置片库」一致）----
const clearDialogOpen = ref(false)
const clearTarget = ref<CollectSource | null>(null)
const clearKey = ref('')
const clearError = ref('')
const clearSubmitting = ref(false)
/** 后台派生清理进度（弹窗内展示 + 轮询） */
const clearProgress = ref<manageApi.collect.PurgeProgress | null>(null)
let clearTimer: number | undefined
// 弹窗可能被 ESC / 点遮罩关闭（不经 closeClear）⇒ 用 watch 兜住所有关闭路径，
// 否则每 1s 的轮询会在用户已经看不到进度时继续空转；onUnmounted 再兜一层。
watch(clearDialogOpen, (open) => {
  if (!open) stopClearPoll()
})
onUnmounted(stopClearPoll)

const CLEAR_STAGE_LABEL: Record<string, string> = {
  idle: '未开始',
  deleting: '正在删除派生表',
  done: '已完成',
  failed: '失败'
}
function clearStageLabel(s: string): string {
  return CLEAR_STAGE_LABEL[s] ?? s
}

function stopClearPoll(): void {
  if (clearTimer !== undefined) {
    window.clearInterval(clearTimer)
    clearTimer = undefined
  }
}

function startClearPoll(id: string): void {
  stopClearPoll()
  clearTimer = window.setInterval(() => {
    void manageApi.collect
      .sourcePurgeProgress(id, { silent: true })
      .then((p) => {
        clearProgress.value = p
        if (p.stage === 'done' || p.stage === 'failed' || p.stage === 'idle') stopClearPoll()
      })
      .catch(() => stopClearPoll())
  }, 1000)
}

function openClear(row: CollectSource): void {
  clearTarget.value = row
  clearKey.value = ''
  clearError.value = ''
  clearProgress.value = null
  stopClearPoll()
  clearDialogOpen.value = true
}

function closeClear(): void {
  stopClearPoll()
  clearDialogOpen.value = false
}

async function submitClear(): Promise<void> {
  clearError.value = ''
  const row = clearTarget.value
  if (!row) return
  if (clearKey.value.trim() !== row.id.trim()) {
    clearError.value = '请完整输入资源站标识以确认'
    return
  }
  clearSubmitting.value = true
  try {
    const res = await manageApi.collect.clearSourceData(row.id, { silent: true })
    toast('success', `已清空 ${row.id}：源行 ${res.deleted} 条`)
    clearKey.value = ''
    clearProgress.value = { siteId: row.id, stage: 'deleting', total: 0, done: 0, rows: 0, percent: 0 }
    startClearPoll(row.id)
  } catch (e: unknown) {
    clearError.value = e instanceof Error ? e.message : '清空失败'
  } finally {
    clearSubmitting.value = false
  }
}

async function submitReset(): Promise<void> {
  resetError.value = ''
  if (!resetKey.value) {
    resetError.value = '请输入重置密钥'
    return
  }
  resetSubmitting.value = true
  try {
    await manageApi.collect.resetSpider(resetKey.value, { silent: true })
    toast('success', '影视数据已重置, 全量采集已开始, 请耐心等待')
    resetDialogOpen.value = false
  } catch (e: unknown) {
    resetError.value = e instanceof Error ? e.message : '重置失败'
  } finally {
    resetSubmitting.value = false
  }
}

// ---- 健康面板低频轮询(30s): 健康调度器自动停采/恢复、后台采集完成后汇总与徽标自行更新,
// 不必手动点刷新; 弹窗打开时暂停, 避免表单填写中途行序/数据跳动。参照 BannerListView。
const HEALTH_POLL_MS = 30_000
let healthTimer: number | undefined
function scheduleHealthPoll(): void {
  stopHealthPoll()
  healthTimer = window.setInterval(() => {
    if (dialogOpen.value || resetDialogOpen.value || testingAll.value || testingPlayAll.value) return
    void loadHealth()
  }, HEALTH_POLL_MS)
}
function stopHealthPoll(): void {
  if (healthTimer !== undefined) {
    window.clearInterval(healthTimer)
    healthTimer = undefined
  }
}
onBeforeUnmount(stopHealthPoll)

onMounted(() => {
  void load()
  void loadHealth()
  scheduleHealthPoll()
})
</script>

<template>
  <!-- 页面根: flex 高度链(.jc-manage-main 提供), 表格 fit 自适应 -->
  <div class="flex flex-1 min-h-0 flex-col gap-[var(--jc-space-3)]">
  <!-- 加载失败: 明确报错 + 重试, 不落到"暂无采集源"空态(§C8#1 收口 ManageErrorState banner) -->
  <ManageErrorState
    v-if="loadError && !loading"
    variant="banner"
    title="加载失败"
    :description="loadError"
    retry-label="点击重试"
    @retry="load"
  />

  <ManageTable
    :columns="columns"
    :rows="displayRows"
    row-key="id"
    :loading="loading"
    actions-width="300px"
    :empty="loadError ? undefined : '暂无采集源，点击右上角新增'"
  >
    <template #toolbar>
      <!-- 健康档位筛选（原页头「健康/降级/已停采/未测」汇总挪来这里）：点 chip 过滤列表 -->
      <ManageTabs
        v-if="hasAnyHealth"
        variant="chip"
        :model-value="healthFilter"
        :tabs="healthTabs"
        @update:model-value="healthFilter = $event"
      />
      <!-- ml-auto：右侧按钮组恒定贴右。健康 chips 是异步到的（hasAnyHealth 首帧 false → 后面才渲染），
           若靠 toolbar 的 justify-between，初始只有这一个子项会被摆到左侧，数据到了再跳右（2026-12-19 用户反馈跳位置） -->
      <div class="flex gap-[var(--jc-space-2)] items-center flex-wrap ml-auto">
        <label class="text-sm text-secondary shrink-0">采集时长:</label>
        <div class="w-[120px] shrink-0">
          <ManageSelect
            v-model="spiderHours"
            :options="HOURS_OPTIONS"
            aria-label="采集时长"
          />
        </div>
        <ManageButton variant="ghost" :loading="testingAll" @click="runApiTestAll">
          <BaseIcon name="refresh" size="16px" /> 全部测采集
        </ManageButton>
        <ManageButton variant="ghost" :loading="testingPlayAll" @click="runPlayTestAll">
          <BaseIcon name="refresh" size="16px" /> 全部测播放
        </ManageButton>
        <ManageButton variant="ghost" @click="cycleSort">
          {{ SORT_LABELS[sortMode] }}
        </ManageButton>
        <ManageButton variant="danger" @click="openReset">
          <BaseIcon name="trash" size="16px" /> 重置库存
        </ManageButton>
        <ManageButton variant="gradient" @click="openAdd">
          <BaseIcon name="plus" size="16px" /> 新增
        </ManageButton>
      </div>
    </template>

    <template #cell="{ row }">
      <!-- 名称列: 名称(有站点网址时可点跳转) + 类型/角色徽标 + URI 副行 -->
      <!-- (标签/状态/采集片数/测速各列已改 Column.render, 不再走插槽) -->
      <div class="flex flex-col gap-[var(--jc-space-1)] min-w-0">
        <div class="flex items-center gap-[var(--jc-space-2)] flex-wrap">
          <a
            v-if="row.siteUrl"
            :href="row.siteUrl"
            target="_blank"
            rel="noopener noreferrer"
            class="font-[var(--jc-fw-medium)] text-primary underline decoration-dotted underline-offset-4 hover:text-[var(--jc-action)]"
            :title="`打开站点网址: ${row.siteUrl}`"
          >{{ row.name }}</a>
          <span v-else class="font-[var(--jc-fw-medium)] text-primary">{{ row.name }}</span>
          <BaseTag variant="default" size="xs" title="接口返回类型">
            {{ row.resultModel === 0 ? 'JSON' : 'XML' }}
          </BaseTag>
          <BaseTag v-if="health[row.id]?.isMaster" variant="purple" size="xs" title="当前主站(决定影片目录)">
            主站
          </BaseTag>
          <BaseTag
            v-else-if="row.id === recommendedMasterId"
            variant="success"
            size="xs"
            title="健康源中目录最全, 建议设为主站(换主站会重排 mid, 需手动确认)"
          >
            荐主站
          </BaseTag>
        </div>
        <span
          class="text-muted text-xs font-[var(--jc-font-mono)] truncate max-w-[280px]"
          :title="row.uri"
        >
          {{ row.uri }}
        </span>
      </div>
    </template>

    <template #actions="{ row }">
      <div class="flex gap-[var(--jc-space-1)] justify-end items-center flex-wrap">
        <ManageButton
          variant="ghost"
          size="sm"
          :loading="testingId === row.id"
          title="服务端: 采集 API 延时 + 成功率"
          @click="runApiTest(row)"
        >
          测采集
        </ManageButton>
        <ManageButton
          variant="ghost"
          size="sm"
          :loading="testingPlayId === row.id"
          title="浏览器端: 直连 CDN 的视频加载速度"
          @click="runPlayTest(row)"
        >
          测播放
        </ManageButton>
        <ManageButton
          variant="ghost"
          size="sm"
          :disabled="!row.state || busyId === row.id"
          :title="row.state ? '触发采集任务' : '源已停用, 请先启用'"
          @click="startSpider(row)"
        >采集</ManageButton>
        <ManageButton
          variant="ghost"
          size="sm"
          :loading="busyId === row.id"
          :disabled="!!busyId && busyId !== row.id"
          @click="toggleState(row)"
        >
          {{ row.state ? '停用' : '启用' }}
        </ManageButton>
        <ManageButton
          variant="ghost"
          size="sm"
          :disabled="!!busyId"
          @click="openEdit(row)"
        >编辑</ManageButton>
        <ManageButton
          variant="danger"
          size="sm"
          :disabled="!!busyId"
          @click="openClear(row)"
        >清空数据</ManageButton>
        <ManageButton
          variant="danger"
          size="sm"
          :disabled="!!busyId"
          @click="remove(row)"
        >删除</ManageButton>
      </div>
    </template>
  </ManageTable>

  <ManageSheet
    v-model="dialogOpen"
    :title="editing ? '编辑采集源' : '新增采集源'" mobile-mode="fullsheet">
    <div class="flex flex-col gap-[var(--jc-space-4)]">
      <ManageFormField v-if="!editing" label="资源站标识" required
        hint="规则：小写字母开头，仅小写字母/数字/下划线，2~32 字符；保存后不可修改（例：src_lz）">
        <ManageInput v-model="form.id" placeholder="例如：src_lz" />
      </ManageFormField>
      <ManageFormField label="名称" required>
        <ManageInput v-model="form.name" placeholder="例如：飞速影视" />
      </ManageFormField>
      <ManageFormField label="采集 URI" required>
        <ManageInput v-model="form.uri" placeholder="https://..." />
      </ManageFormField>
      <ManageFormField
        label="站点网址"
        hint="可选, 源站官网链接; 填了之后列表里站点名可点击跳转"
      >
        <ManageInput v-model="form.siteUrl" placeholder="https://example.com" />
      </ManageFormField>
      <ManageFormField
        label="标签"
        hint="线路说明, 如「高清」「播放快/高清」「香港加速」「720P」; 最长 32 字, 可留空（会随详情接口 sources[].label 下发）"
      >
        <ManageInput v-model="form.label" placeholder="例如：高清" />
      </ManageFormField>
      <ManageFormField label="返回类型" required>
        <ManageSelect
          v-model="form.resultModel"
          :options="RESULT_MODEL_OPTIONS"
          aria-label="返回类型"
        />
      </ManageFormField>
      <ManageFormField label="站点等级">
        <ManageSelect v-model="form.grade" :options="GRADE_OPTIONS" aria-label="站点等级" />
      </ManageFormField>
      <ManageFormField label="资源类型">
        <ManageSelect v-model="form.collectType" :options="COLLECT_TYPE_OPTIONS" aria-label="资源类型" />
      </ManageFormField>
      <ManageFormField label="采集间隔（毫秒）">
        <ManageInput v-model="form.interval" type="number" placeholder="0" />
        <p class="mt-[var(--jc-space-1)] text-[var(--jc-text-muted)] text-[length:var(--jc-fs-caption)] leading-snug">
          ≥300 时该源按单线程限速采集；默认仅全量或超过 200 页时并发（主站 ≤12、附属 ≤8），增量采集自动单线程
        </p>
      </ManageFormField>
      <ManageFormField label="同步图片">
        <ManageSwitch v-model="form.syncPictures" />
      </ManageFormField>
      <ManageFormField label="启用">
        <ManageSwitch v-model="form.state" />
      </ManageFormField>
      <p v-if="formError" class="text-xs text-[var(--jc-danger)]">{{ formError }}</p>
    </div>
    <template #footer>
      <ManageButton variant="ghost" @click="dialogOpen = false">取消</ManageButton>
      <ManageButton variant="gradient" :loading="submitting" @click="submit">
        保存
      </ManageButton>
      <ManageButton variant="gradient" :loading="submitting" @click="submitAndTest">
        保存并测速
      </ManageButton>
    </template>
  </ManageSheet>

  <!-- 重置库存 confirm dialog (密钥校验) -->
  <ManageSheet v-model="clearDialogOpen" title="按源清空数据" mobile-mode="sheet">
      <div class="flex flex-col gap-[var(--jc-space-4)]">
        <p class="text-sm text-secondary">
          <BaseIcon name="info" size="14px" class="inline align-middle mr-1 text-[var(--jc-danger)]" />
          <template v-if="!clearProgress">
            将清空源 <strong class="text-[var(--jc-danger)]">{{ clearTarget?.id }}</strong> 的
            <strong class="text-[var(--jc-danger)]">全部源行</strong>，并在后台异步清除派生表数据。<strong>不可撤销</strong>。
          </template>
          <template v-else>
            已开始清理源 <strong class="text-[var(--jc-danger)]">{{ clearTarget?.id }}</strong>，派生表在后台分批删除，
            <strong>请勿关闭页面</strong>。
          </template>
        </p>
        <ManageInput v-if="!clearProgress" v-model="clearKey" placeholder="输入资源站标识以确认" />
        <p v-if="clearError && !clearProgress" class="text-xs text-[var(--jc-danger)]">{{ clearError }}</p>

        <!-- 后台派生清理进度（提交后出现，1s 轮询） -->
        <div v-if="clearProgress" class="flex flex-col gap-[var(--jc-space-1)]">
          <div class="h-2 w-full overflow-hidden rounded-[var(--jc-radius-full)] bg-[var(--jc-progress-bg)]">
            <div
              class="h-full bg-[var(--jc-danger)] transition-all duration-300"
              :style="{ width: clearProgress.percent + '%' }"
            />
          </div>
          <p class="text-sm text-primary">
            <strong>{{ clearStageLabel(clearProgress.stage) }}</strong> · {{ clearProgress.percent }}%
          </p>
          <p class="text-xs text-secondary">
            源行 {{ clearProgress.done }}/{{ clearProgress.total }} · 已删派生行 {{ clearProgress.rows }}
          </p>
          <p v-if="clearProgress.error" class="text-xs text-[var(--jc-danger)]">{{ clearProgress.error }}</p>
        </div>
      </div>
      <template #footer>
        <ManageButton variant="ghost" @click="closeClear">{{ clearProgress ? '关闭' : '取消' }}</ManageButton>
        <ManageButton
          v-if="!clearProgress"
          variant="danger"
          :loading="clearSubmitting"
          @click="submitClear"
        >确认清空</ManageButton>
      </template>
    </ManageSheet>

    <ManageSheet v-model="resetDialogOpen" title="重置影片库存" mobile-mode="sheet">
    <div class="flex flex-col gap-[var(--jc-space-4)]">
      <p class="text-sm text-secondary">
        <BaseIcon name="info" size="14px" class="inline align-middle mr-1 text-[var(--jc-danger)]" />
        此操作将<strong class="text-[var(--jc-danger)]">清空全部影片数据</strong>并对所有已启用的采集源触发全量重新采集, <strong>不可撤销</strong>。
      </p>
      <ManageFormField label="重置密钥" required hint="联系系统管理员获取">
        <ManageInput v-model="resetKey" type="password" placeholder="请输入密钥" />
      </ManageFormField>
      <p v-if="resetError" class="text-xs text-[var(--jc-danger)]">{{ resetError }}</p>
    </div>
    <template #footer>
      <ManageButton variant="ghost" @click="resetDialogOpen = false">取消</ManageButton>
      <ManageButton variant="danger" :loading="resetSubmitting" @click="submitReset">
        确认重置
      </ManageButton>
    </template>
  </ManageSheet>
  </div>
</template>
