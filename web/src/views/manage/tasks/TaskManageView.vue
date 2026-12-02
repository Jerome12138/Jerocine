<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as collectApi from '@/api/manage/collect'
import * as tasksApi from '@/api/manage/tasks'
import type { TaskCenterItem } from '@/api/manage/tasks'
import type { SpiderJob } from '@/api/manage/collect'
import type { CollectFailure, CronTask, TaskOverview, TaskRun } from '@/types/manage'
import ManageCard from '@/components/manage/ManageCard.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import ManageTable, { type Column } from '@/components/manage/ManageTable.vue'
import ManageTabs from '@/components/manage/ManageTabs.vue'
import type { TabItem } from '@/components/manage/ManageTabs.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import StatusTag from '@/components/manage/StatusTag.vue'
import type { StatusMap } from '@/components/manage/StatusTag.vue'
import { useRoute, useRouter } from 'vue-router'
import { usePagedList } from '@/composables/usePagedList'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { toast } from '@/api/http'
import { openManageDialog } from '@/composables/useManageDialog'
import TaskSettingDialog from './TaskSettingDialog.vue'
import { confirm } from '@/composables/useConfirm'
import CronTaskDialog from './CronTaskDialog.vue'
import { manageApi } from '@/api'
import { formatDateTime } from '@/utils/format'

/**
 * 任务管理: 统一展示全部定时/手动任务。
 * - 统计卡: 运行中 / 今日成功 / 今日失败 / 待补采
 * - 运行中: 采集 job 实时进度(Redis), 失败显示原因, 支持暂停/继续/取消/重跑
 * - 历史记录: 任务运行台账(task_run), 失败原因可查, 失败任务一键重跑
 *   (重跑是后台受理: 榜单刷新实测 1-2 分钟, 服务端登记台账后即返回 202, 结果看历史)
 * - 失败记录: 页级失败台账(待补采, 分页) + 补采全部/单条
 *
 * 提示口径: 写操作经 useAsyncAction 单点提示 + { silent: true }(拦截器的通用提示关闭,
 * 页面差异化文案不与拦截器叠两条); 后台轮询用的读接口也 silent, 失败只降级页内状态不刷 toast。
 */
type TabKey = 'running' | 'schedule' | 'history' | 'errs' | 'failures'

const TAB_KEYS: readonly TabKey[] = ['running', 'schedule', 'history', 'errs', 'failures']

const route = useRoute()
const router = useRouter()

/** 当前页签放 URL `?tab=`：刷新/回退/分享链接都停在原页签（此前刷新一律跳回「近期任务」） */
function tabFromQuery(): TabKey {
  const q = route?.query?.tab
  const v = Array.isArray(q) ? q[0] : q
  return v && (TAB_KEYS as readonly string[]).includes(v) ? (v as TabKey) : 'running'
}

/** 取 query 里的单个字符串（数组取第一个），缺省为空串 */
function qStr(k: string): string {
  const v = route?.query?.[k]
  return (Array.isArray(v) ? v[0] : v) ?? ''
}

const activeTab = ref<TabKey>(tabFromQuery())

// 浏览器前进/后退：URL 变了要跟着切页签 + 同步历史筛选（type/status/page 都在 URL 里）
watch(
  () => [route?.query?.tab, route?.query?.status, route?.query?.type, route?.query?.page],
  () => {
    const t = tabFromQuery()
    if (t === activeTab.value) {
      if (t === 'history') applyRunQuery()
      return
    }
    activeTab.value = t
    if (t === 'history') applyRunQuery()
    void loadAll()
  }
)

// 状态词汇表 → StatusTag(替代 jobStateVariant/Text 等自写映射)
const JOB_STATE_MAP: StatusMap = {
  running: { label: '采集中', variant: 'brand' },
  paused: { label: '已暂停', variant: 'warning' },
  done: { label: '已完成', variant: 'success' },
  error: { label: '失败', variant: 'danger' },
  canceled: { label: '已取消', variant: 'danger' }
}
/** 计划任务启停状态 */
const CRON_STATE_MAP: StatusMap = {
  on: { label: '启用', variant: 'success' },
  off: { label: '停用', variant: 'default' }
}

const RUN_STATUS_MAP: StatusMap = {
  running: { label: '运行中', variant: 'brand' },
  success: { label: '成功', variant: 'success' },
  failed: { label: '失败', variant: 'danger' },
  canceled: { label: '已取消', variant: 'warning' }
}

// ---- 统计卡 ----
const ov = ref<TaskOverview>({ running: 0, todaySuccess: 0, todayFailed: 0, pendingFailures: 0, todayHealed: 0 })

// ---- 运行中 job ----
const jobs = ref<SpiderJob[]>([])
/** 正在运行的内置任务（来自调度器内存 busy；QuietOnSuccess 任务台账里没有 running 行，
 *  只看台账会永远为空 —— 用户实测"手动执行豆瓣/横图看不到"） */
interface BuiltinRunningItem {
  key: string
  name: string
  note: string
  /** true=在跑（画进度条）；false=刚结束（只显示 x/y 文字） */
  running: boolean
  /** 任务状态（running / paused / succeeded / failed …）：决定显示哪些操作按钮 */
  state: string
  /** 后端给的批次说明（如"第 1 轮 · 共 28961 部仍无评分"）；有就单独展示 */
  message?: string
  /** 有进度就用它显示（豆瓣批次等异步任务会给出 total/done） */
  progress?: { total: number; done: number; failed: number; unit: string } | null
}
const builtinRunning = ref<BuiltinRunningItem[]>([])
const jobsLoading = ref(false)
/** 统一任务中心：内置 + 采集，一份列表 */
const tcList = ref<TaskCenterItem[]>([])
const tcLoading = ref(false)
const tcBusy = ref<Record<string, boolean>>({})
const collapsed = ref<Record<string, boolean>>(loadCollapsed())

const TC_STATE_MAP: StatusMap = {
  running: { label: '运行中', variant: 'brand' },
  paused: { label: '已暂停', variant: 'warning' },
  succeeded: { label: '已完成', variant: 'success' },
  failed: { label: '失败', variant: 'danger' },
  canceled: { label: '已取消', variant: 'warning' },
  idle: { label: '空闲', variant: 'default' }
}

const COLLAPSE_KEY = 'jc.taskcenter.collapsed'

function loadCollapsed(): Record<string, boolean> {
  try {
    return JSON.parse(localStorage.getItem(COLLAPSE_KEY) ?? '{}') as Record<string, boolean>
  } catch {
    return {}
  }
}

function toggleGroup(key: string): void {
  collapsed.value = { ...collapsed.value, [key]: !collapsed.value[key] }
  localStorage.setItem(COLLAPSE_KEY, JSON.stringify(collapsed.value))
}

/** 分组：内置类 / 采集类（空组不显示） */
const tcGroups = computed(() => {
  const groups = [
    { key: 'builtin', label: '内置任务', items: tcList.value.filter((t) => t.kind === 'builtin') },
    { key: 'collect', label: '采集定时任务', items: tcList.value.filter((t) => t.kind !== 'builtin') }
  ]
  return groups.filter((g) => g.items.length > 0)
})

async function loadTc(): Promise<void> {
  tcLoading.value = true
  try {
    const r = await tasksApi.taskCenterTasks()
    tcList.value = r.list ?? []
    // 采集任务完整实体（编辑弹窗用）；失败不影响列表展示
    try {
      cronRows.value = await manageApi.cron.list()
    } catch {
      cronRows.value = []
    }
    // 选中的任务可能已被停用/删除，剔除不存在的
    const keys = new Set(tcList.value.map((t) => t.key))
    picked.value = picked.value.filter((k) => keys.has(k))
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '任务列表加载失败')
  } finally {
    tcLoading.value = false
  }
}

/** 批量选择（计划任务） */
const picked = ref<string[]>([])
const allPicked = computed(() => tcList.value.length > 0 && picked.value.length === tcList.value.length)

function togglePick(key: string): void {
  picked.value = picked.value.includes(key) ? picked.value.filter((k) => k !== key) : [...picked.value, key]
}

function togglePickAll(): void {
  picked.value = allPicked.value ? [] : tcList.value.map((t) => t.key)
}

async function batchState(enabled: boolean): Promise<void> {
  if (!picked.value.length) return
  // 停用时后端会回报"此刻正在跑"的任务：那些只标记停用，等本轮跑完才真正停下
  let deferred: string[] = []
  await run({
    confirm: {
      title: enabled ? '批量启用' : '批量停用',
      desc: `将对选中的 ${picked.value.length} 个任务执行${enabled ? '启用' : '停用'}（只改计划，不中断正在跑的实例）。`,
      okText: '确定'
    },
    action: async () => {
      const r = await tasksApi.taskCenterBatchState(picked.value, enabled)
      deferred = r.deferred ?? []
      return r
    },
    successMsg: enabled ? '已批量启用' : '已批量停用',
    after: async () => {
      if (deferred.length) {
        toast('info', `${deferred.length} 个任务正在运行，将在本轮运行结束后停止`)
      }
      picked.value = []
      await loadTc()
    }
  })
}

/** 任务行内进度文案（无进度时给空串，前端不画进度条） */
async function runTask(t: TaskCenterItem): Promise<void> {
  tcBusy.value = { ...tcBusy.value, [t.key]: true }
  try {
    await tasksApi.taskCenterRun(t.key)
    toast('success', `已提交执行：${t.name}`)
    setTimeout(() => void loadTc(), 1500)
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '触发失败')
  } finally {
    tcBusy.value = { ...tcBusy.value, [t.key]: false }
  }
}

async function editTask(t: TaskCenterItem): Promise<void> {
  // TaskSettingDialog 的 confirm 不带 payload（取消也走 confirm 关闭）⇒ 无法从返回值判断存没存，
  // 所以关窗后**一律重拉**（一次列表请求，成本可忽略）；否则编辑后页面不刷新（用户实测）
  await openManageDialog<boolean>({
    title: `编辑任务 · ${t.name}`,
    component: TaskSettingDialog,
    props: { task: t },
    width: '560px'
  })
  await loadTc()
}

// ---- 采集任务的建模面（任务类型/采集时长/资源站）----
// 2026-11-26：原「定时任务页」下线，新建/编辑/删除采集任务统一收在这里；
// 任务中心自己的「编辑」只负责调度与启停（TaskSettingDialog）。
const cronDialogOpen = ref(false)
/** 采集任务原始实体（任务中心的 TaskCenterItem 只有 key，编辑弹窗要 model/time/ids/remark） */
const cronRows = ref<CronTask[]>([])
const cronEditing = ref<CronTask | null>(null)

function openCronCreate(): void {
  cronEditing.value = null
  cronDialogOpen.value = true
}

function openCronEdit(t: TaskCenterItem): void {
  // 任务中心的行只带 key（cron:<id>），这里按 id 从原始 cron 列表里取完整实体
  const id = t.key.startsWith('cron:') ? t.key.slice('cron:'.length) : ''
  const row = cronRows.value.find((r) => r.id === id)
  if (!row) {
    toast('error', '未找到该采集任务，请刷新后重试')
    return
  }
  cronEditing.value = row
  cronDialogOpen.value = true
}

async function removeCron(t: TaskCenterItem): Promise<void> {
  const id = t.key.startsWith('cron:') ? t.key.slice('cron:'.length) : ''
  if (!id) return
  const ok = await confirm({
    title: '确认删除任务？',
    desc: `任务「${t.name}」删除后不可恢复`,
    okText: '删除',
    danger: true
  })
  if (!ok) return
  try {
    await manageApi.cron.remove(id)
    toast('success', '已删除')
    await loadAll()
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '删除失败')
  }
}

/** 毫秒 → 人类可读："5s" / "300ms" */
function fmtInterval(ms: number): string {
  return ms >= 1000 ? `${Math.round(ms / 100) / 10}s` : `${ms}ms`
}

/** 豆瓣批次的任务 key（停止是批级别的，两个任务共用） */
function isDoubanKey(key: string): boolean {
  return key === 'builtin:douban_score' || key === 'builtin:douban_backfill'
}

/** 豆瓣两个任务（共用同一条后台批次，停止是批级别的） */
function isDoubanTask(t: TaskCenterItem): boolean {
  return t.key === 'builtin:douban_score' || t.key === 'builtin:douban_backfill'
}

async function pauseDouban(): Promise<void> {
  try {
    const r = await tasksApi.doubanBatchPause()
    toast('info', r.paused ? '已请求暂停（当前这一部跑完即停，可继续）' : '当前没有批次在跑')
    setTimeout(() => void loadTc(), 1500)
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '暂停失败')
  }
}

async function resumeDouban(): Promise<void> {
  try {
    const r = await tasksApi.doubanBatchResume()
    toast('info', r.resumed ? '已继续' : '没有处于暂停的批次')
    setTimeout(() => void loadTc(), 1500)
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '继续失败')
  }
}

async function stopDouban(): Promise<void> {
  try {
    const r = await tasksApi.doubanBatchStop()
    toast('info', r.stopped ? '已请求中止豆瓣批次（当前这一部跑完即停）' : '当前没有豆瓣批次在跑')
    setTimeout(() => void loadTc(), 1500)
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '中止失败')
  }
}

const cronRunning = ref<Record<string, boolean>>({})

const jobsError = ref('') // 列表加载失败: 页内错误态+重试, 不伪装成"暂无任务"

// ---- 历史台账(usePagedList: 筛选 runStatus/runType 闭包捕获, elapsedMs 派生在 fetch 映射) ----
const runStatus = ref('')
const runType = ref('')
const RUN_SIZE = 20

interface RunRow extends TaskRun {
  elapsedMs: number
}

const {
  rows: runRows,
  total: runTotal,
  current: runPage,
  pageSize: runPageSize,
  loading: runsLoading,
  search: searchRuns,
  load: loadRuns
} = usePagedList<RunRow>({
  fetch: async (page, size) => {
    const resp = await tasksApi.runs({
      status: runStatus.value || undefined,
      type: runType.value || undefined,
      page,
      size
    })
    return {
      list: (resp?.list ?? []).map((r) => ({ ...r, elapsedMs: Math.max(0, r.endedAt - r.startedAt) })),
      total: resp?.page?.total ?? 0
    }
  },
  immediate: false
})

// ---- 失败台账(待补采, usePagedList; 本页只看待补采 status=0) ----
const FAIL_SIZE = 20 // 与补采中心页(/manage/collect/failures)对齐
const {
  rows: failures,
  total: failTotal,
  current: failPage,
  pageSize: failPageSize,
  load: loadFailures
} = usePagedList<CollectFailure>({
  fetch: async (page, size) => {
    const resp = await collectApi.failures({ status: 0, page, size }, { silent: true })
    return { list: resp?.list ?? [], total: resp?.page?.total ?? 0 }
  },
  pageSize: FAIL_SIZE,
  immediate: false
})

const sourceNames = ref<Record<string, string>>({})

const POLL_ACTIVE_MS = 5000
const POLL_IDLE_MS = 30_000
let timer: number | undefined

const hasActive = (): boolean =>
  jobs.value.some((j) => j.state === 'running' || j.state === 'paused') ||
  runRows.value.some((r) => r.status === 'running')

async function loadOverview(): Promise<void> {
  try {
    ov.value = await tasksApi.overview({ silent: true })
  } catch {
    /* 统计卡失败不阻塞页面 */
  }
}

/**
 * 正在运行的内置任务（台账 running，kind != cron）。
 *
 * 为什么需要：近期任务原来只列采集 job（Redis 里的 per-source 进度），而"手动执行 · 横图补采"
 * 这类内置任务只写台账、没有 Redis job ⇒ 在近期任务里完全看不到（用户实测提问）。
 * 这里把台账里正在跑的内置任务并进来，采集 job 与内置任务在同一个页签能看到。
 */
/**
 * 正在运行的内置任务 —— 两个来源取并集（各有盲区）：
 *   ① 任务中心列表 state==='running'：带**实时进度**（豆瓣批次），且状态已按任务归属
 *   ② 调度器内存 busy：覆盖 QuietOnSuccess 的高频任务（backdrop/health/year_verify 的 Status 是静态 idle）
 * 采集 job 走 Redis，不在这里。
 */
let builtinFetchedAt = 0
const BUILTIN_FETCH_MIN_MS = 10_000

async function loadBuiltinRunning(): Promise<void> {
  // 节流：active 轮询 5s 一次，但 /task-center/tasks 要装配 10 来条查询，
  // 没必要每轮都拉；10s 一次足够（进度条本身也不是秒级精度）
  const nowFetch = Date.now()
  if (builtinFetchedAt && nowFetch - builtinFetchedAt < BUILTIN_FETCH_MIN_MS) return
  builtinFetchedAt = nowFetch
  try {
    const [tc, sched] = await Promise.all([
      tasksApi.taskCenterTasks().catch(() => ({ list: [] as TaskCenterItem[] })),
      tasksApi
        .taskCenterSchedule()
        .catch(() => ({ items: [], gateOpen: false, tickMs: 0, now: 0 }))
    ])
    const items: BuiltinRunningItem[] = []
    const seen = new Set<string>()
    const recentMs = 30 * 60 * 1000
    const nowMs = Date.now()
    for (const t of tc.list ?? []) {
      if (t.kind !== 'builtin') continue
      const at = t.lastRunAt || t.startedAt || 0
      const running = t.state === 'running'
      // 运行中一律列出；已结束的只留"最近 30 分钟内"的（与采集 job 的口径一致）
      const recentlyDone = !running && at > 0 && nowMs - at <= recentMs
      if (!running && !recentlyDone) continue
      seen.add(t.key)
      items.push({ key: t.key, name: t.name, note: runTypeText(t.type), progress: t.progress,
        running, state: t.state, message: t.message })
    }
    for (const x of sched.items ?? []) {
      if (!x.running || x.kind !== 'builtin' || seen.has(x.key)) continue
      seen.add(x.key)
      items.push({ key: x.key, name: x.name, note: x.scheduleText, running: true, state: 'running' })
    }
    builtinRunning.value = items
  } catch {
    builtinRunning.value = []
  }
}

async function loadJobs(): Promise<void> {
  jobsLoading.value = true
  void loadBuiltinRunning()
  try {
    jobs.value = (await collectApi.spiderJobs({ silent: true })) ?? []
    jobsError.value = ''
  } catch (e) {
    // 轮询失败不弹全局 toast(后台静默重试), 页内给错误态+重试
    jobsError.value = (e as Error)?.message ?? '加载运行中任务失败'
  } finally {
    jobsLoading.value = false
  }
}

async function loadSources(): Promise<void> {
  try {
    const list = (await collectApi.list({ silent: true })) ?? []
    const map: Record<string, string> = {}
    for (const s of list) map[s.id] = s.name || s.id
    sourceNames.value = map
  } catch {
    /* 源名缺失时直接显示 id */
  }
}

async function loadAll(): Promise<void> {
  void loadOverview()
  if (activeTab.value === 'running') void loadJobs()
  // 历史页的类型下拉同样依赖 tcList（注册表 + cron 任务），否则只有"采集/补采"两项
  if (activeTab.value === 'schedule' || activeTab.value === 'history') void loadTc()
  if (activeTab.value === 'history') void loadRuns()
  if (activeTab.value === 'errs') void loadErrRuns()
  if (activeTab.value === 'failures') void loadFailures()
}

function schedulePoll(): void {
  if (timer) window.clearTimeout(timer)
  const delay = hasActive() ? POLL_ACTIVE_MS : POLL_IDLE_MS
  timer = window.setTimeout(() => {
    void loadAll()
    schedulePoll()
  }, delay)
}

function stopPoll(): void {
  if (timer) {
    window.clearTimeout(timer)
    timer = undefined
  }
}

function switchTab(tab: TabKey): void {
  activeTab.value = tab
  // 只改 query、不新增历史记录；默认页签（running）不写进 URL，避免 ?tab=running 噪音
  if (router) {
    const q = { ...(route?.query ?? {}) }
    if (tab === 'running') delete q.tab
    else q.tab = tab
    // 离开历史页：清掉历史专属筛选，避免粘在其他页签的 URL 上
    if (tab !== 'history') {
      delete q.status
      delete q.type
      delete q.page
    }
    void router.replace({ query: q })
  }
  void loadAll()
}

onMounted(() => {
  tickTimer = setInterval(() => { nowTick.value = Date.now() }, 1000)
  void loadSources()
  // 直接带 ?tab=history&type=... 打开时先把 URL 筛选灌进 refs，再统一拉取
  if (activeTab.value === 'history') applyRunQuery()
  void loadAll()
  schedulePoll()
})

onBeforeUnmount(() => {
  stopPoll()
  if (tickTimer) clearInterval(tickTimer)
  tickTimer = null
})

// ---- 写操作: useAsyncAction 单点提示(busy 防连点, silent 关拦截器提示) ----
const { busy, run } = useAsyncAction()

async function pause(id: string): Promise<void> {
  await run({
    action: () => collectApi.spiderJobPause(id, { silent: true }),
    successMsg: '已暂停',
    after: loadJobs
  })
}

async function resume(id: string): Promise<void> {
  await run({
    action: () => collectApi.spiderJobResume(id, { silent: true }),
    successMsg: '已继续',
    after: loadJobs
  })
}

async function cancelJob(j: SpiderJob): Promise<void> {
  await run({
    confirm: {
      title: '取消采集任务',
      desc: `确认取消 [${j.sourceName}] 的采集? 已完成的页面会保留, 未完成的页面会丢弃.`
    },
    action: () => collectApi.spiderJobCancel(j.sourceId, { silent: true }),
    successMsg: '已取消',
    after: loadJobs
  })
}

/** 重跑一个已失败的采集 job: 按原时长(hour)重新触发同源采集 */
async function rerunJob(j: SpiderJob): Promise<void> {
  await run({
    confirm: {
      title: '重跑采集任务',
      desc: `重新采集 [${j.sourceName}]? 时长 ${j.hour > 0 ? `近 ${j.hour}h` : '全量'}.`
    },
    action: () =>
      collectApi.startSpider(
        { id: j.sourceId, ids: [], time: j.hour > 0 ? j.hour : -1, batch: false },
        { silent: true }
      ),
    successMsg: '已重新触发',
    after: loadJobs
  })
}

// ---- 历史台账操作 ----
// 行级防连点: 重跑请求在途时禁用该行按钮。服务端是后台受理(202 立即返回),
// 等待窗口虽短, 双击仍会登记两条台账(榜单刷新第二条撞 busy 记 canceled 行)。
const rerunBusyId = ref(0)

async function rerunRun(r: TaskRun): Promise<void> {
  rerunBusyId.value = r.id
  await run({
    confirm: {
      title: '重跑任务',
      desc: `重新执行 [${r.name}]? 会登记一条新的任务记录.`
    },
    action: () => tasksApi.rerun(r.id, { silent: true }),
    // 后台受理: 服务端登记台账后即返回, 榜单刷新要跑 1-2 分钟, 不在这里等结果
    successMsg: '已提交, 结果见历史记录',
    after: () => {
      runPage.value = 1
      return Promise.all([loadRuns(), loadOverview()]).then(() => undefined)
    }
  })
  rerunBusyId.value = 0
}

// 筛选变更 → 回第 1 页重查(search 在第 1 页时直接 load)
/** 历史筛选写回 URL：刷新/回退/分享链接都复现同一视图 */
function syncRunQuery(): void {
  if (!router) return
  const q: Record<string, string> = { tab: 'history' }
  if (runStatus.value) q.status = runStatus.value
  if (runType.value) q.type = runType.value
  if (runPage.value > 1) q.page = String(runPage.value)
  void router.replace({ query: q })
}

/** 从 URL 读历史筛选（含「计划任务」行跳过来带的 type）；值变了才触发一次拉取 */
function applyRunQuery(): void {
  const st = qStr('status')
  const ty = qStr('type')
  const pg = Math.max(1, Number(qStr('page')) || 1)
  const filterChanged = st !== runStatus.value || ty !== runType.value
  const pageChanged = pg !== runPage.value
  runStatus.value = st
  runType.value = ty
  if (pageChanged) runPage.value = pg // watch(current) 自动重拉
  else if (filterChanged) void searchRuns() // 换条件回第一页
}

function changeRunStatus(): void {
  syncRunQuery()
  void searchRuns()
}

/** 计划任务行 → 历史记录：内置按 type、采集按 `cron:<id>`（后端支持该 type 前缀） */
function openHistoryRow(t: TaskCenterItem): void {
  const ty = t.kind === 'collect' ? t.key : t.type
  runStatus.value = ''
  runType.value = ty
  runPage.value = 1
  if (router) {
    void router.push({ query: { tab: 'history', type: ty } })
    return
  }
  activeTab.value = 'history'
  void loadRuns()
}

// 翻页也写回 URL（页码 >1 才带 page，第 1 页不写避免噪音）
watch(runPage, () => {
  if (activeTab.value === 'history') syncRunQuery()
})

// ---- 任务异常（所有定时/内置任务的失败台账，支持重跑/忽略）----
const errRuns = ref<TaskRun[]>([])
const errIgnored = ref<TaskRun[]>([])
const errLoading = ref(false)
/** 待处理异常是否已加载过（决定页签徽标是否展示，避免"假 0"） */
const errLoaded = ref(false)
const showIgnoredRuns = ref(false)

async function loadErrRuns(): Promise<void> {
  errLoading.value = true
  try {
    // 「待处理」= 未被后续成功覆盖的失败（已重跑成功的旧失败不再打扰）
    const r = await tasksApi.pendingRuns(200)
    errRuns.value = r.items ?? []
    if (showIgnoredRuns.value) {
      const ri = await tasksApi.runs({ status: 'failed', ignored: true, page: 1, size: 20 })
      errIgnored.value = ri.list ?? []
    } else {
      errIgnored.value = []
    }
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '异常列表加载失败')
  } finally {
    errLoading.value = false
    errLoaded.value = true
  }
}

async function rerunTaskRun(row: TaskRun): Promise<void> {
  await run({
    confirm: {
      title: '重新执行',
      desc: `将按「${row.name}」的类型重新触发一次（不改变原计划）。`,
      okText: '执行'
    },
    action: () => tasksApi.rerunRun(row.id),
    successMsg: '已提交重跑',
    after: loadErrRuns
  })
}

async function ignoreTaskRun(row: TaskRun, ignored: boolean): Promise<void> {
  await run({
    action: () => tasksApi.ignoreRun(row.id, ignored),
    successMsg: ignored ? '已忽略（仍保留记录）' : '已恢复提示',
    after: loadErrRuns
  })
}

// ---- 失败记录操作 ----
async function recover(ids?: number[]): Promise<void> {
  await run({
    action: async () => {
      const r = await collectApi.recoverFailures(ids, { silent: true })
      // 动态成功文案(带服务端回填的 pending 数) → action 内自管, run 不再传静态 successMsg
      toast('success', `已提交补采 (待处理 ${r.pending} 条)`)
      void loadFailures()
      void loadOverview()
    }
  })
}

// ---- 展示格式化 ----
function fmtTime(ms: number): string {
  return ms ? formatDateTime(ms) : '—'
}

// 运行中任务的"当前时长"：每秒重算一次，页面不用等轮询才更新
const nowTick = ref(Date.now())
let tickTimer: ReturnType<typeof setInterval> | null = null

function fmtElapsedFrom(startMs: number): string {
  if (!startMs) return '—'
  return fmtDuration(Math.max(0, nowTick.value - startMs))
}

function fmtDuration(ms: number): string {
  if (ms <= 0) return '—'
  const s = Math.floor(ms / 1000)
  // 亚秒级不写 "0s"（会让人以为没跑），统一显示 ~0s
  if (s < 1) return '~0s'
  if (s < 60) return `${s}s`
  const m = Math.floor(s / 60)
  if (m < 60) return `${m}m ${s % 60}s`
  const h = Math.floor(m / 60)
  return `${h}h ${m % 60}m`
}

/**
 * 进度条配色：
 *  - 运行中 = 品牌渐变（与旧版一致）
 *  - 已完成 = 成功绿（之前误用了不存在的 --jc-accent，渲染出来是灰的）
 *  - 暂停 = 琥珀 / 失败 = 红
 */
function barClass(j: SpiderJob): string {
  if (j.state === 'paused') return 'bg-[var(--jc-warning)]'
  if (j.state === 'error') return 'bg-[var(--jc-danger)]'
  if (j.state === 'done') return 'bg-[var(--jc-success)]'
  return 'bg-[linear-gradient(90deg,var(--jc-brand-purple),var(--jc-brand-cyan))]'
}

/** 进度文案：总数未知时不给假进度（"共 ? 页 · 0%" 是上一版的观感问题） */
/** 任务是否"活跃"（在跑/暂停）—— 只有活跃才画进度条、才显示百分比 */
function isJobActive(state: string): boolean {
  return state === 'running' || state === 'paused'
}

function progressText(j: SpiderJob): string {
  if (j.totalPages <= 0) {
    if (j.state === 'running') return '准备中…'
    if (j.state === 'done') return '已完成（无分页数据）'
    if (j.state === 'error') return '失败'
    return '—'
  }
  return `已完成 ${j.donePages} / 共 ${j.totalPages} 页 · ${fmtPercent(j)}%`
}

function fmtPercent(j: SpiderJob): number {
  if (j.totalPages <= 0) return 0
  return Math.min(100, Math.round((j.donePages / j.totalPages) * 100))
}

function runKindText(kind: TaskRun['kind']): string {
  return kind === 'cron' ? '定时' : '手动'
}

/** task_type → 中文。新增任务时在这里补一行（漏了就会在页面露出英文 key，如 backdrop）。 */
const RUN_TYPE_TEXT: Record<string, string> = {
  collect: '采集',
  recover: '补采',
  category_cover: '分类覆盖',
  // 内置任务（与 Def.Type 同名）
  douban_score: '豆瓣评分',
  douban_backfill: '豆瓣欠账补查',
  domain_fetch: '域名公告拉取',
  hot_refresh: '榜单热度',
  backdrop: '横图补采',
  health: '源健康巡检',
  year_verify: '年份核实',
  history_prune: '台账清理'
}
function runTypeText(t: string): string {
  return RUN_TYPE_TEXT[t] ?? t
}

const historyColumns: Column<RunRow>[] = [
  { key: 'startedAt', label: '开始时间', width: '150px' },
  { key: 'name', label: '任务', width: '200px' },
  { key: 'kind', label: '触发', width: '70px', align: 'center' },
  { key: 'type', label: '类型', width: '90px', align: 'center' },
  { key: 'status', label: '状态', width: '90px', align: 'center' },
  { key: 'message', label: '结果', width: '240px' },
  { key: 'error', label: '失败原因' },
  { key: 'elapsedMs', label: '耗时', width: '90px', align: 'center' }
]

const failureColumns: Column<CollectFailure>[] = [
  { key: 'createdAt', label: '失败时间', width: '150px' },
  { key: 'sourceId', label: '采集源', width: '120px' },
  { key: 'pageNo', label: '页码', width: '80px', align: 'center' },
  { key: 'cause', label: '失败原因' },
  { key: 'attempts', label: '重复', width: '70px', align: 'center' },
  { key: 'status', label: '状态', width: '90px', align: 'center' }
]

const canRecoverAll = computed(() => ov.value.pendingFailures > 0)

/** 计划任务行是否有可显示的进度文字（只有内置多接口任务有；采集 cron 的页级进度不显示） */
const hasRowProgress = (t: TaskCenterItem): boolean =>
  t.kind === 'builtin' && !!t.progress && t.progress.total > 0

/** 时间展示：当日只给 HH:mm，跨天才带 MM-DD（列表里 90% 是当天，省一截宽度） */
function fmtWhen(ms: number): string {
  if (!ms) return ''
  const d = new Date(ms)
  const now = new Date()
  const sameDay =
    d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()
  const hh = String(d.getHours()).padStart(2, '0')
  const mm = String(d.getMinutes()).padStart(2, '0')
  if (sameDay) return `${hh}:${mm}`
  const mo = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  return `${mo}-${dd} ${hh}:${mm}`
}

/** 去掉"完成 · "、"补查完成："、"检查 N 条待补采："这类无信息前缀，只留实质内容 */
function stripResultPrefix(msg: string): string {
  return msg
    .replace(/^检查\s*\d+\s*条待补采\s*[:：]\s*/, '')
    .replace(/^完成\s*[·:：]\s*/, '')
    .replace(/^[^：:]{0,8}完成\s*[：:]\s*/, '')
    .trim()
}

/**
 * 结果摘要：优先失败原因，其次上次运行的 message。
 * 「完成」「ok」这类零信息文案直接吞掉（历史遗留写法），有内容的（如
 * "补查完成：更新 490，豆瓣无评分 1510，失败 0（耗时 5h35m34s）"）
 * 比单纯的 2000/2000 更能说明跑了什么。
 */
/** 右侧展示串：时间在前、结果在后（时间为空则只给结果） */
function rowWithTime(t: TaskCenterItem): string {
  const at = fmtWhen(t.lastRunAt || t.startedAt)
  if (!at) return rowResult(t)
  return [`上次 ${at}`, rowResult(t)].filter((x) => x).join(' ')
}

function rowResult(t: TaskCenterItem): string {
  const err = (t.error ?? '').trim()
  if (err) return err
  const msg = (t.message ?? '').trim()
  if (!msg) return ''
  const cleaned = stripResultPrefix(msg)
  if (!cleaned || cleaned === '完成' || cleaned === '执行完成' || cleaned === 'ok' || cleaned === 'OK') return ''
  return cleaned
}

/** 「已完成 x/y 部 · z%」——只在 hasRowProgress 为真时调用 */
function rowProgressText(t: TaskCenterItem): string {
  const p = t.progress
  if (!p || p.total <= 0) return ''
  return `已完成 ${p.done}/${p.total} ${p.unit} · ${Math.round((p.done / p.total) * 100)}%`
}

const statCard = (_label: string, _value: number | string, danger = false): string =>
  `stat-card${danger ? ' stat-card--danger' : ''}`

// 历史台账筛选下拉(value 保字符串类型)
const RUN_STATUS_OPTIONS = [
  { label: '全部', value: '' },
  { label: '运行中', value: 'running' },
  { label: '成功', value: 'success' },
  { label: '失败', value: 'failed' },
  { label: '已取消', value: 'canceled' }
]
/**
 * 历史筛选下拉**动态生成**：内置任务按注册表里的 type、采集任务按 `cron:<id>` 逐条列出。
 * 写死四项的老做法必然漏项（用户实测"类型里找不到豆瓣补查"），以后新增任务这里自动跟上。
 */
const RUN_TYPE_OPTIONS = computed<{ label: string; value: string }[]>(() => {
  const opts: { label: string; value: string }[] = [
    { label: '全部', value: '' },
    { label: '采集(全部)', value: 'collect' },
    { label: '补采', value: 'recover' }
  ]
  const seen = new Set(opts.map((o) => o.value))
  const builtin: { label: string; value: string }[] = []
  const collect: { label: string; value: string }[] = []
  for (const t of tcList.value) {
    // 内置按 type 过滤（台账只有 task_type，没有行级标识），同 type 的多行合并成一项是正确行为
    const value = t.kind === 'collect' ? t.key : t.type
    if (!value || seen.has(value)) continue
    seen.add(value)
    const opt = { label: t.name || runTypeText(t.type), value }
    ;(t.kind === 'collect' ? collect : builtin).push(opt)
  }
  // 顺序稳定：内置按文案、采集按任务名，避免刷新时选项顺序抖动
  builtin.sort((a, b) => a.label.localeCompare(b.label, 'zh'))
  collect.sort((a, b) => a.label.localeCompare(b.label, 'zh'))
  opts.push(...builtin, ...collect)
  // 当前筛选值已不在列表里（任务被删）：补一项，避免下拉显示空值
  if (runType.value && !seen.has(runType.value)) {
    opts.push({ label: runTypeText(runType.value), value: runType.value })
  }
  return opts
})

// 下划线页签(ManageTabs): count 徽标替代旧「运行中 (N)」内联文案
const tabs = computed<TabItem<TabKey>[]>(() => [
  {
    value: 'running',
    label: '近期任务',
    count:
      jobs.value.filter((j) => j.state === 'running' || j.state === 'paused').length +
      builtinRunning.value.length
  },
  { value: 'schedule', label: '计划任务', count: tcList.value.length },
  { value: 'history', label: '历史记录', count: runTotal.value },
  // 两个**不同维度**，不要混在一个页签里：
  //   errs     = 任务级台账（task_run）：某个任务跑失败了，且之后没成功过
  //   failures = 采集页级（collect_failure）：某页没采到，等着补采
  // 徽标只在**加载过**之后才给（否则未进页签时恒显示 0，看起来像"没有异常"）
  { value: 'errs', label: '任务异常', count: errLoaded.value ? errRuns.value.length : undefined },
  { value: 'failures', label: '失败页补采', count: ov.value.pendingFailures }
])
</script>

<template>
  <div class="container-page flex flex-1 min-h-0 flex-col py-[var(--jc-space-5)]">
    <header class="flex items-center justify-between mb-[var(--jc-space-5)]">
      <div>
        <h1 class="text-2xl font-[var(--jc-fw-semibold)]">任务中心</h1>
        <p class="text-muted text-sm mt-[var(--jc-space-1)]">
          内置任务与采集任务的统一入口：计划、状态、手动执行与失败重跑
        </p>
      </div>
      <div class="flex items-center gap-[var(--jc-space-3)]">
        <span class="text-muted text-sm" v-if="jobsLoading || runsLoading">刷新中…</span>
        <ManageButton variant="outline" @click="loadAll">手动刷新</ManageButton>
      </div>
    </header>

    <!-- 统计卡（统一 ManageCard，口径 = 仪表盘统计卡） -->
    <div class="grid grid-cols-2 lg:grid-cols-4 gap-[var(--jc-space-3)] mb-[var(--jc-space-5)]">
      <ManageCard
        :value="ov.running"
        label="运行中任务"
        icon="play"
        tint="from-[#6366f1] to-[#22d3ee]"
      />
      <ManageCard
        :value="ov.todaySuccess"
        label="今日成功"
        icon="check"
        tint="from-[#22c55e] to-[#4ad1e5]"
      />
      <ManageCard
        label="今日失败"
        icon="alert"
        tint="from-[#f97316] to-[#ef4444]"
        :danger="ov.todayFailed > 0"
      >
        <span class="text-secondary text-xs truncate">今日失败</span>
        <span class="flex items-baseline gap-[var(--jc-space-2)]">
          <span
            class="text-[length:var(--jc-fs-lg)] md:text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-black)] tabular-nums"
            :class="ov.todayFailed > 0 ? 'text-[var(--jc-color-danger,#ef4444)]' : ''"
          >{{ ov.todayFailed }}</span>
          <!-- 待处理 = 今日失败 − 之后已跑成功的 -->
          <span v-if="ov.todayFailed > 0" class="ml-auto text-xs text-muted">
            待处理 {{ Math.max(0, ov.todayFailed - (ov.todayHealed ?? 0)) }} 条
          </span>
        </span>
      </ManageCard>
      <ManageCard
        :value="ov.pendingFailures"
        label="待补采失败页"
        icon="refresh"
        tint="from-[#eab308] to-[#f97316]"
        :danger="ov.pendingFailures > 0"
      />
    </div>

    <!-- 页签(ManageTabs underline) -->
    <ManageTabs
      class="mb-[var(--jc-space-4)]"
      :model-value="activeTab"
      :tabs="tabs"
      variant="underline"
      @update:model-value="switchTab"
    />

    <!-- ===== 运行中 ===== -->
    <template v-if="activeTab === 'running'">
      <!-- 正在运行的内置任务（台账口径）：采集 job 有 Redis 进度、内置任务只有台账，
           此前"手动执行 · 横图补采"在近期任务里完全看不到 -->
      <section v-if="builtinRunning.length" class="mb-[var(--jc-space-4)] flex flex-col gap-[var(--jc-space-2)]">
        <div class="flex items-center gap-[var(--jc-space-2)]">
          <h3 class="text-sm font-[var(--jc-fw-medium)]">内置任务动态</h3>
          <span class="text-xs text-muted">{{ builtinRunning.length }} 个（含最近 30 分钟结束的）</span>
        </div>
        <article
          v-for="r in builtinRunning"
          :key="r.key"
          class="flex flex-col justify-center gap-[var(--jc-space-1)] rounded-card bg-surface px-[var(--jc-space-3)] py-[var(--jc-space-2)] min-h-[76px] shadow-card"
        >
          <div class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
            <StatusTag :value="r.state || 'running'" :map="TC_STATE_MAP" size="sm" />
            <BaseTag variant="purple" size="xs">内置</BaseTag>
            <span class="text-sm font-[var(--jc-fw-medium)]">{{ r.name }}</span>
            <!-- 有进度就显示（豆瓣批次 x/y 部 + %），没有才回落到说明文案 -->
            <span v-if="r.progress && r.progress.total > 0" class="ml-auto text-xs text-secondary tabular-nums">
              已完成 {{ r.progress.done }}/{{ r.progress.total }} {{ r.progress.unit }} ·
              {{ Math.round((r.progress.done / r.progress.total) * 100) }}%
            </span>
            <!-- 批次位置（第 N 轮 / 共 M 部仍无评分）：直接显示后端 message，
                 不再用 note.includes('轮') 嗅探 —— note 是类型名，永远不含"轮"，那条件恒不成立 -->
            <span v-if="r.message" class="text-xs text-muted">{{ r.message }}</span>
            <span v-else class="ml-auto text-xs text-muted">{{ r.note }}</span>
            <template v-if="isDoubanKey(r.key)">
              <ManageButton
                v-if="r.state === 'running'"
                size="sm"
                variant="outline"
                @click="pauseDouban"
              >暂停</ManageButton>
              <ManageButton
                v-if="r.state === 'paused'"
                size="sm"
                variant="primary"
                @click="resumeDouban"
              >继续</ManageButton>
              <ManageButton
                v-if="r.state === 'running' || r.state === 'paused'"
                size="sm"
                variant="danger"
                @click="stopDouban"
              >停止</ManageButton>
            </template>
          </div>
          <!-- 与采集进度同款的细进度条：多接口任务运行时一眼看到完成度；
               没有条时整块不渲染，卡片底部不会留白（2026-11-27 用户要求） -->
          <div
            v-if="(r.running || r.state === 'paused') && r.progress && r.progress.total > 0"
            class="h-1 w-full overflow-hidden rounded-full bg-[var(--jc-border-default)]"
            data-testid="builtin-bar"
          >
            <div
              class="h-full rounded-full transition-all"
              style="background: linear-gradient(90deg, var(--jc-brand-purple), var(--jc-brand-cyan))"
              :style="{ width: Math.min(100, Math.round((r.progress.done / r.progress.total) * 100)) + '%' }"
            />
          </div>
        </article>
      </section>

      <!-- 加载中: 占位, 不与空态混同 -->
      <div v-if="jobsLoading && jobs.length === 0" class="flex flex-col gap-[var(--jc-space-3)]">
        <BaseSkeleton v-for="i in 3" :key="i" shape="rect" height="72px" />
      </div>

      <!-- 首次加载失败: 明确报错 + 重试, 不落入"暂无任务"空态误导 -->
      <div v-else-if="jobsError && jobs.length === 0" class="jc-tm-empty">
        加载失败: {{ jobsError }}.
        <div class="mt-[var(--jc-space-3)]">
          <ManageButton variant="outline" @click="loadJobs">点击重试</ManageButton>
        </div>
      </div>

      <!-- 有内置任务在跑时，下面这句"暂无采集任务"会与上方区块自相矛盾 -->
      <div v-else-if="jobs.length === 0 && !builtinRunning.length" class="jc-tm-empty">
        暂无正在运行 / 最近 30 分钟内结束的采集任务. 去
        <RouterLink to="/manage/collect" class="text-link">采集源列表</RouterLink>
        启动一个.
      </div>

      <div v-else class="flex flex-col gap-[var(--jc-space-4)]">
        <article
          v-for="j in jobs"
          :key="j.sourceId"
          class="flex flex-col justify-center gap-[var(--jc-space-1)] rounded-card bg-surface px-[var(--jc-space-3)] py-[var(--jc-space-2)] min-h-[76px] shadow-card"
        >
          <!-- 一行放完：状态 / 名称 / 目标 / 启动 / 耗时 / 进度 / 操作 -->
          <div class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
            <StatusTag :value="j.state" :map="JOB_STATE_MAP" size="sm" />
            <span class="text-sm font-[var(--jc-fw-medium)]">{{ j.sourceName }}</span>
            <BaseTag variant="info" size="xs">采集</BaseTag>
            <span class="text-xs text-muted">目标 {{ j.hour > 0 ? `近 ${j.hour} 小时` : '全量' }}</span>
            <span class="text-xs text-muted">启动 {{ j.startedAt ? formatDateTime(j.startedAt * 1000) : '—' }}</span>
            <span class="text-xs text-muted tabular-nums">
              耗时 {{ j.state === 'running' && j.startedAt
                ? fmtElapsedFrom(j.startedAt * 1000)
                : (j.elapsedMs > 0 ? fmtDuration(j.elapsedMs) : '—') }}
            </span>

            <!-- 文字进度一直保留（完成态也显示"已完成 x/共 y 页 · 100%"）；
                 只有下方的**进度条**按活跃态隐藏（2026-11-26 用户要求：只删条、留文字） -->
            <span class="ml-auto text-xs tabular-nums" :class="j.totalPages > 0 ? 'text-secondary' : 'text-muted'">
              {{ progressText(j) }}
            </span>
            <!-- 失败页数也放右侧（紧跟进度），不再独占第二行左侧 -->
            <span v-if="j.failedPages > 0" class="text-xs text-[var(--jc-danger)]">失败 {{ j.failedPages }} 页</span>

            <div class="flex gap-[var(--jc-space-1)]">
              <ManageButton
                v-if="j.state === 'running'"
                variant="outline"
                size="sm"
                :disabled="busy"
                @click="pause(j.sourceId)"
              >暂停</ManageButton>
              <ManageButton
                v-if="j.state === 'paused'"
                variant="primary"
                size="sm"
                :disabled="busy"
                @click="resume(j.sourceId)"
              >继续</ManageButton>
              <ManageButton
                v-if="j.state === 'running' || j.state === 'paused'"
                variant="danger"
                size="sm"
                :disabled="busy"
                @click="cancelJob(j)"
              >取消</ManageButton>
              <ManageButton
                v-if="j.state === 'error' || j.state === 'canceled'"
                variant="primary"
                size="sm"
                :disabled="busy"
                @click="rerunJob(j)"
              >重跑</ManageButton>
            </div>
          </div>

          <!-- 细进度条：只在**在跑/暂停**时画；终态（完成/失败/取消）不再挂条，
               否则一条满格进度条看起来像还在跑（2026-11-26 用户反馈） -->
          <div
            v-if="j.totalPages > 0 && isJobActive(j.state)"
            data-testid="job-bar"
            class="h-1 w-full overflow-hidden rounded-full bg-[var(--jc-border-default)]"
          >
            <div
              class="h-full rounded-full transition-all"
              :class="barClass(j)"
              :style="{ width: fmtPercent(j) + '%' }"
            />
          </div>

          <!-- 失败原因：没有时整块不渲染，正文下方不再留一条空行间距 -->
          <div
            v-if="j.state === 'error' && j.error"
            class="flex flex-wrap items-center gap-[var(--jc-space-3)] text-xs"
          >
            <span
              class="flex min-w-0 flex-1 items-start gap-1 text-[var(--jc-danger)]"
            >
              <!-- ⚠ size 是 CSS 长度：必须带单位（裸 "14" 会失效 → 图标撑到天然大小，
                   用户实测"感叹号太大"）。同理别写数字。 -->
              <BaseIcon name="info" size="14px" class="mt-[2px] shrink-0" />
              <span class="break-all">{{ j.error }}</span>
            </span>
          </div>
        </article>
      </div>
    </template>

    <!-- ===== 计划任务（统一任务中心：内置 + 采集）===== -->
    <!-- 注意：这里必须是 v-else-if —— 写成 v-if 会另起一条链，末尾的 v-else(失败记录)
         就会在「近期任务」页签下一起渲染（2026-11-26 用户实测到的问题） -->
    <template v-else-if="activeTab === 'schedule'">
      <div v-if="tcLoading && tcList.length === 0" class="flex flex-col gap-[var(--jc-space-3)]">
        <BaseSkeleton v-for="i in 3" :key="i" shape="rect" height="72px" />
      </div>

      <div v-else class="flex flex-col gap-[var(--jc-space-4)]">
        <!-- 批量操作：启用 / 停用（只改计划，不影响正在跑的实例） -->
        <div class="flex flex-wrap items-center gap-[var(--jc-space-3)] rounded-card bg-surface p-[var(--jc-space-3)] shadow-card">
          <label class="flex items-center gap-1 text-xs text-muted">
            <input type="checkbox" :checked="allPicked" @change="togglePickAll" />
            全选
          </label>
          <span class="text-xs text-muted">已选 {{ picked.length }} / {{ tcList.length }}</span>
          <ManageButton size="sm" variant="outline" :disabled="!picked.length || busy" @click="batchState(true)">批量启用</ManageButton>
          <ManageButton size="sm" variant="outline" :disabled="!picked.length || busy" @click="batchState(false)">批量停用</ManageButton>
          <ManageButton size="sm" variant="primary" class="ml-auto" @click="openCronCreate">新建采集任务</ManageButton>
        </div>

        <section v-for="g in tcGroups" :key="g.key" class="flex flex-col gap-[var(--jc-space-2)]">
          <button
            type="button"
            class="jc-hotarea flex items-center gap-[var(--jc-space-2)] text-left text-sm font-[var(--jc-fw-medium)]"
            @click="toggleGroup(g.key)"
          >
            <span class="text-xs text-muted">{{ collapsed[g.key] ? '▸' : '▾' }}</span>
            <span>{{ g.label }}</span>
            <span class="text-xs text-muted">{{ g.items.length }} 项</span>
          </button>

          <div v-show="!collapsed[g.key]" class="flex flex-col gap-[var(--jc-space-2)]">
            <article
              v-for="t in g.items"
              :key="t.key"
              class="flex flex-col justify-center gap-[var(--jc-space-1)] rounded-card bg-surface px-[var(--jc-space-3)] py-[var(--jc-space-2)] min-h-[76px] shadow-card"
            >
              <!-- 第一行：识别 + 状态 + 上次/下次 + 操作 -->
              <div class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
                <input
                  type="checkbox"
                  :checked="picked.includes(t.key)"
                  @change="togglePick(t.key)"
                />
                <StatusTag :value="t.enabled ? 'on' : 'off'" :map="CRON_STATE_MAP" size="sm" />
                <BaseTag :variant="t.kind === 'builtin' ? 'purple' : 'info'" size="xs">
                  {{ t.kind === 'builtin' ? '内置' : '采集' }}
                </BaseTag>
                <span class="text-sm font-[var(--jc-fw-medium)]">{{ t.name }}</span>
                <!-- 计划任务是长期周期任务，"已完成/已取消"没有意义（行尾已有上次运行时间）；
                     只保留需要人注意的两态：运行中 / 失败 -->
                <StatusTag
                  v-if="t.state === 'running' || t.state === 'paused' || t.state === 'failed'"
                  :value="t.state"
                  :map="TC_STATE_MAP"
                  size="xs"
                />
                <!-- 已停用但仍有一轮在跑：停用不中断本轮，跑完才真正停下（页面必须说真话） -->
                <span v-if="!t.enabled && t.state === 'running'" class="text-xs text-warning">
                  本轮结束后停止
                </span>

                <!-- 右侧组：下次时间 + 操作按钮一起贴右，「下次」紧挨在按钮左侧。
                     只给这个组挂 ml-auto —— 内外都挂会把「下次」顶到行中间。 -->
                <div class="ml-auto flex flex-wrap items-center gap-[var(--jc-space-2)]">
                  <!-- 只保留下次；从未跑过的显示"未运行"（用户要求去掉「上次 xx:xx」） -->
                  <span
                    v-if="t.nextAt || (!t.lastRunAt && !t.startedAt)"
                    class="text-xs text-muted"
                  >
                    <template v-if="t.nextAt">下次 {{ fmtWhen(t.nextAt) }}</template>
                    <template v-else>未运行</template>
                  </span>
                  <div class="flex flex-wrap items-center gap-[var(--jc-space-1)]">
                <ManageButton
                  size="sm"
                  variant="ghost"
                  :loading="!!tcBusy[t.key]"
                  @click="runTask(t)"
                >立即执行</ManageButton>
                <!-- 该任务自己的台账记录：内置按 type、采集按 cron:<id> 精确过滤 -->
                <ManageButton
                  size="sm"
                  variant="ghost"
                  @click="openHistoryRow(t)"
                >历史</ManageButton>
                <ManageButton
                  v-if="t.kind === 'collect'"
                  size="sm"
                  variant="ghost"
                  @click="openCronEdit(t)"
                >编辑</ManageButton>
                <ManageButton
                  v-else-if="t.editable && t.editable.length"
                  size="sm"
                  variant="ghost"
                  @click="editTask(t)"
                >编辑</ManageButton>
                <!-- 豆瓣批次（评分同步/欠账补查）是后台 long-running，给一个中止入口：
                     否则对端限流时只能重启容器才能停 -->
                <ManageButton
                  v-if="isDoubanTask(t) && t.state === 'running'"
                  size="sm"
                  variant="outline"
                  @click="pauseDouban"
                >暂停</ManageButton>
                <ManageButton
                  v-if="isDoubanTask(t) && t.state === 'paused'"
                  size="sm"
                  variant="primary"
                  @click="resumeDouban"
                >继续</ManageButton>
                <ManageButton
                  v-if="isDoubanTask(t) && (t.state === 'running' || t.state === 'paused')"
                  size="sm"
                  variant="danger"
                  @click="stopDouban"
                >停止</ManageButton>
                <ManageButton
                  v-if="t.kind === 'collect'"
                  size="sm"
                  variant="danger"
                  @click="removeCron(t)"
                >删除</ManageButton>
                  </div>
                </div>
              </div>

              <!-- 第二行：描述（计划/目标/间隔）+ 右侧进度/失败原因；相邻项之间用「|」分隔 -->
              <div class="task-meta flex flex-wrap items-center text-xs text-muted">
                <span>计划 {{ t.scheduleText }}</span>
                <span v-if="t.target">目标 {{ t.target }}</span>
                <!-- 只显示**真实配置**的间隔；没有可配间隔的任务不再回落到说明性文案（用户要求去掉） -->
                <span v-if="t.intervalMs > 0">间隔 {{ fmtInterval(t.intervalMs) }}</span>
                <!-- 右侧：跑着看进度，跑完看"时间 + 结果摘要"（摘要里的"完成："等前缀已剥掉） -->
                <!-- 运行中/已暂停：**批次说明 + 进度一起显示**。
                     之前只显示 x/y，把"第1轮 · 待补27475"这条上下文吞掉了（用户实测）。 -->
                <template v-if="hasRowProgress(t) && (t.state === 'running' || t.state === 'paused')">
                  <span v-if="rowResult(t)" class="ml-auto">{{ rowResult(t) }}</span>
                  <span class="tabular-nums" :class="rowResult(t) ? '' : 'ml-auto'">{{ rowProgressText(t) }}</span>
                </template>
                <span
                  v-else-if="rowResult(t)"
                  class="ml-auto max-w-[520px] truncate"
                  :class="[t.error ? 'task-meta-error text-[var(--jc-danger)]' : '']"
                  :title="rowResult(t)"
                >{{ rowWithTime(t) }}</span>
                <span
                  v-else-if="hasRowProgress(t)"
                  class="ml-auto tabular-nums"
                >{{ rowProgressText(t) }}</span>
                <span
                  v-else-if="fmtWhen(t.lastRunAt || t.startedAt)"
                  class="ml-auto tabular-nums"
                >上次 {{ fmtWhen(t.lastRunAt || t.startedAt) }}</span>

              </div>
            </article>
          </div>
        </section>

        <p class="text-xs text-muted">
          计划任务到点自动执行；这里的「立即执行」等同手动触发一次（不影响原计划）。
          暂停/继续/停止在「近期任务」里对正在运行的采集任务操作。
        </p>
      </div>
    </template>

    <!-- ===== 历史记录 ===== -->
    <template v-else-if="activeTab === 'history'">
      <ManageTable
        :columns="historyColumns"
        :rows="runRows"
        row-key="id"
        :loading="runsLoading"
        :total="runTotal"
        v-model:current="runPage"
        :page-size="runPageSize"
        :empty="'暂无任务记录'"
      >
        <template #toolbar>
          <div class="flex items-center gap-[var(--jc-space-3)] flex-wrap">
            <label class="text-sm text-muted flex items-center gap-[var(--jc-space-1)]">
              状态
              <ManageSelect
                v-model="runStatus"
                :options="RUN_STATUS_OPTIONS"
                aria-label="状态"
                class="w-[120px]"
                @update:model-value="changeRunStatus"
              />
            </label>
            <label class="text-sm text-muted flex items-center gap-[var(--jc-space-1)]">
              类型
              <ManageSelect
                v-model="runType"
                :options="RUN_TYPE_OPTIONS"
                aria-label="类型"
                class="w-[120px]"
                @update:model-value="changeRunStatus"
              />
            </label>
          </div>
        </template>

        <template #cell="{ row, col }">
          <template v-if="col.key === 'startedAt'">
            <span class="text-xs text-muted whitespace-nowrap">{{ fmtTime(row.startedAt) }}</span>
          </template>
          <template v-else-if="col.key === 'name'">
            <span class="text-sm font-[var(--jc-fw-medium)]">{{ row.name }}</span>
            <span v-if="row.sourceId && row.sourceId !== row.name" class="text-xs text-muted ml-[var(--jc-space-1)]">
              ({{ sourceNames[row.sourceId] || row.sourceId }})
            </span>
          </template>
          <template v-else-if="col.key === 'kind'">
            <BaseTag :variant="row.kind === 'cron' ? 'default' : 'brand'" size="sm">
              {{ runKindText(row.kind) }}
            </BaseTag>
          </template>
          <template v-else-if="col.key === 'type'">
            <span class="text-xs text-muted">{{ runTypeText(row.type) }}</span>
          </template>
          <template v-else-if="col.key === 'status'">
            <StatusTag :value="row.status" :map="RUN_STATUS_MAP" />
          </template>
          <template v-else-if="col.key === 'message'">
            <span class="line-clamp-2 text-xs text-muted break-all" :title="row.message">{{ row.message || '—' }}</span>
          </template>
          <template v-else-if="col.key === 'error'">
            <span v-if="row.error" class="text-xs text-danger break-all" :title="row.error">{{ row.error }}</span>
            <span v-else class="text-muted text-xs">—</span>
          </template>
          <template v-else-if="col.key === 'elapsedMs'">
            <span class="text-xs text-muted">{{ fmtDuration(row.elapsedMs) }}</span>
          </template>
        </template>

        <template #actions="{ row }">
          <div class="flex gap-[var(--jc-space-1)] justify-end">
            <ManageButton
              v-if="row.status === 'failed'"
              variant="primary"
              size="sm"
              :disabled="rerunBusyId === row.id || busy"
              @click="rerunRun(row)"
            >
              {{ rerunBusyId === row.id ? '提交中…' : '重跑' }}
            </ManageButton>
            <span v-else-if="row.status === 'running'" class="text-muted text-xs flex items-center">执行中…</span>
            <span v-else class="text-muted text-xs">—</span>
          </div>
        </template>
      </ManageTable>
    </template>

    <!-- ===== 任务异常（任务级台账：失败且其后没成功过；与"失败页补采"是两个维度）===== -->
    <template v-else-if="activeTab === 'errs'">
      <section class="flex flex-col gap-[var(--jc-space-2)]">
        <div class="flex flex-wrap items-center gap-[var(--jc-space-3)]">
          <h3 class="text-sm font-[var(--jc-fw-medium)]">任务异常</h3>
          <span class="text-xs text-muted">{{ errRuns.length }} 条待处理</span>
          <label class="ml-auto flex items-center gap-1 text-xs text-muted">
            <input v-model="showIgnoredRuns" type="checkbox" @change="loadErrRuns" />
            显示已忽略
          </label>
        </div>
        <p v-if="errLoading" class="text-xs text-muted">加载中…</p>
        <p v-else-if="!errRuns.length && !errIgnored.length" class="text-xs text-muted">
          没有待处理异常。任务失败后只要之后成功跑过一次（含重跑）就不再提示；全部失败仍可在「历史记录」里查。
        </p>
        <article
          v-for="r in [...errRuns, ...errIgnored]"
          :key="r.id"
          class="flex flex-wrap items-center gap-[var(--jc-space-2)] rounded-card bg-surface p-[var(--jc-space-3)] shadow-card"
        >
          <StatusTag :value="r.status" :map="RUN_STATUS_MAP" size="sm" />
          <BaseTag variant="info" size="xs">{{ r.type }}</BaseTag>
          <span class="text-sm font-[var(--jc-fw-medium)]">{{ r.name }}</span>
          <span class="text-xs text-muted">{{ fmtTime(r.startedAt) }}</span>
          <span v-if="r.endedAt > 0" class="text-xs text-muted">耗时 {{ fmtDuration(r.endedAt - r.startedAt) }}</span>
          <span v-else-if="r.status === 'running'" class="text-xs text-muted tabular-nums">
            耗时 {{ fmtElapsedFrom(r.startedAt) }}
          </span>
          <span class="min-w-0 flex-1 break-all text-xs text-[var(--jc-danger)]">{{ r.error }}</span>
          <span v-if="r.ignored" class="text-xs text-muted">已忽略</span>
          <ManageButton size="sm" variant="ghost" :disabled="busy" @click="rerunTaskRun(r)">重新执行</ManageButton>
          <ManageButton size="sm" variant="ghost" @click="ignoreTaskRun(r, !r.ignored)">
            {{ r.ignored ? '恢复' : '忽略' }}
          </ManageButton>
        </article>
      </section>
    </template>

    <!-- ===== 失败页补采（采集页级：某页没采到，等补采）===== -->
    <template v-else>
      <ManageTable
        :columns="failureColumns"
        :rows="failures"
        row-key="id"
        :total="failTotal"
        v-model:current="failPage"
        :page-size="failPageSize"
        :empty="'暂无待补采的失败页'"
      >
        <template #toolbar>
          <div class="flex items-center gap-[var(--jc-space-3)] flex-wrap">
            <span class="text-sm text-muted">
              待补采
              <span class="font-[var(--jc-fw-semibold)] text-primary">{{ ov.pendingFailures }}</span> 页
            </span>
            <ManageButton
              variant="primary"
              :disabled="!canRecoverAll || busy"
              @click="recover()"
            >{{ busy ? '提交中…' : '补采全部' }}</ManageButton>
            <RouterLink to="/manage/collect/failures" class="text-link text-sm">查看完整补采中心 →</RouterLink>
          </div>
        </template>

        <template #cell="{ row, col }">
          <template v-if="col.key === 'createdAt'">
            <span class="text-xs text-muted whitespace-nowrap">{{ fmtTime(row.createdAt) }}</span>
          </template>
          <template v-else-if="col.key === 'sourceId'">
            <span class="text-xs">{{ sourceNames[row.sourceId] || row.sourceId }}</span>
          </template>
          <template v-else-if="col.key === 'cause'">
            <span class="text-xs text-danger break-all" :title="row.cause">{{ row.cause }}</span>
          </template>
          <template v-else-if="col.key === 'status'">
            <BaseTag variant="warning" size="sm">待补采</BaseTag>
          </template>
          <template v-else>
            {{ row[col.key] ?? '—' }}
          </template>
        </template>

        <template #actions="{ row }">
          <div class="flex justify-end">
            <ManageButton
              variant="outline"
              size="sm"
              :disabled="busy"
              @click="recover([row.id])"
            >补采</ManageButton>
          </div>
        </template>
      </ManageTable>
    </template>
  </div>

  <!-- 采集任务的建模面弹窗（新建/编辑任务类型·时长·资源站） -->
  <CronTaskDialog v-model="cronDialogOpen" :task="cronEditing" @saved="loadTc" />
</template>

<style scoped>
.stat-card {
  background: var(--jc-bg-elevated);
  border: 1px solid var(--jc-border-subtle);
  border-radius: var(--jc-radius-md);
  padding: var(--jc-space-4);
}
.stat-card__value {
  font-size: 28px;
  font-weight: var(--jc-fw-semibold);
  line-height: 1.2;
}
.stat-card__label {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
  margin-top: var(--jc-space-1);
}
.stat-card--danger .stat-card__value {
  color: var(--jc-color-danger, #ef4444);
}

/* 计划任务第二行：相邻描述项之间加「|」分隔（项是条件渲染的，所以用 CSS 而非写死文本）。
   间距口径：竖线左右各留 --jc-space-2，视觉上与文字间距一致；右侧被 ml-auto 推开的项、以及失败原因(task-meta-error)都不挂竖线。 */
.task-meta {
  column-gap: 0;
  row-gap: var(--jc-space-2);
}
.task-meta > span + span:not(.ml-auto):not(.task-meta-error)::before {
  content: '|';
  margin: 0 var(--jc-space-2);
  color: var(--jc-border-default);
}
.task-meta > span.ml-auto {
  padding-left: var(--jc-space-3);
}

.jc-job {
  background: var(--jc-bg-elevated);
  border: 1px solid var(--jc-border-subtle);
  border-radius: var(--jc-radius-md);
  padding: var(--jc-space-4);
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-3);
}
.jc-job__head {
  display: flex;
  align-items: center;
  gap: var(--jc-space-3);
  flex-wrap: wrap;
}
.jc-job__name {
  font-weight: var(--jc-fw-semibold);
  font-size: var(--jc-fs-md);
}
.jc-job__bar {
  position: relative;
  height: 22px;
  background: rgba(255, 255, 255, 0.05);
  border-radius: var(--jc-radius-sm);
  overflow: hidden;
}
.jc-job__bar-fill {
  position: absolute;
  inset: 0 auto 0 0;
  background: linear-gradient(90deg, var(--jc-brand-purple), var(--jc-brand-cyan));
  transition: width var(--jc-dur-base) var(--jc-ease-standard);
}
.jc-job__bar-fill--paused {
  background: linear-gradient(90deg, #d97706, #f59e0b);
  opacity: 0.7;
}
.jc-job__bar-text {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-primary);
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.7);
}
.jc-job__error {
  display: flex;
  align-items: flex-start;
  gap: var(--jc-space-2);
  font-size: var(--jc-fs-xs);
  color: var(--jc-color-danger, #ef4444);
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.3);
  border-radius: var(--jc-radius-sm);
  padding: var(--jc-space-2) var(--jc-space-3);
}
.jc-job__actions {
  display: flex;
  gap: var(--jc-space-2);
  align-items: center;
}
.jc-tm-empty {
  padding: var(--jc-space-12) var(--jc-space-4);
  text-align: center;
  color: var(--jc-text-muted);
  background: var(--jc-bg-elevated);
  border: 1px dashed var(--jc-border-subtle);
  border-radius: var(--jc-radius-md);
}
</style>
