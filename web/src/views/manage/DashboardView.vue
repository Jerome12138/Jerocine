<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { manageApi } from '@/api'
import type { CollectFailure, DashboardStat, DashboardTrends, OnlineOverview, OnlineSession, TaskRun } from '@/types/manage'
import * as telemetryApi from '@/api/manage/telemetry'
import * as tasksApi from '@/api/manage/tasks'
import * as collectApi from '@/api/manage/collect'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import ManageRankList from '@/components/manage/ManageRankList.vue'
import type { ManageRankItem } from '@/components/manage/ManageRankList.vue'
import type { FilmStat, OverviewResp } from '@/api/manage/telemetry'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import ManageTabs from '@/components/manage/ManageTabs.vue'
import ManageCard from '@/components/manage/ManageCard.vue'
import type { ManageCardTone } from '@/components/manage/ManageCard.vue'
import type { TabItem } from '@/components/manage/ManageTabs.vue'
import { formatDateTime, formatShortDateTime } from '@/utils/format'
import { useClientPagedList } from '@/composables/useClientPagedList'

const data = ref<DashboardStat | null>(null)
const loading = ref(true)
const error = ref('')

// ---- 埋点数据(与仪表盘同次加载, 独立容错): 内容热度 Top5 + 站点健康度 ----
const hotFilms = ref<FilmStat[]>([])
const mostFavorited = ref<FilmStat[]>([])
const teleOv = ref<OverviewResp | null>(null)
// ---- 最近任务 / 失败采集（设计稿仪表盘两个列表面板; 各自容错, 失败静默） ----
const recentRuns = ref<TaskRun[]>([])
const recentFailures = ref<CollectFailure[]>([])
const failuresTotal = ref(0)
// ---- 按天趋势（后端 /manage/dashboard/trends，2026-12-19）：趋势条 + 统计卡 sparkline / delta 数据源 ----
const trends = ref<DashboardTrends | null>(null)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  const results = await Promise.allSettled([
    manageApi.system.dashboard(),
    telemetryApi.hotFilms(7, 5),
    telemetryApi.mostFavorited(5),
    telemetryApi.overview(7),
    // 最近任务（任务中心运行台账最新 5 条）/ 待补采页失败（失败台账 status=0 前 5 条）
    tasksApi.runs({ page: 1, size: 5 }),
    collectApi.failures({ status: 0, page: 1, size: 5 }),
    manageApi.system.dashboardTrends(7)
  ])
  if (results[0].status === 'fulfilled') {
    data.value = results[0].value
  } else {
    error.value = results[0].reason instanceof Error ? results[0].reason.message : '加载失败'
  }
  // 埋点数据失败静默(区块显示空态), 不影响主看板
  if (results[1].status === 'fulfilled') hotFilms.value = results[1].value
  if (results[2].status === 'fulfilled') mostFavorited.value = results[2].value
  if (results[3].status === 'fulfilled') teleOv.value = results[3].value
  if (results[4].status === 'fulfilled') recentRuns.value = results[4].value?.list ?? []
  if (results[5].status === 'fulfilled') {
    recentFailures.value = results[5].value?.list ?? []
    failuresTotal.value = results[5].value?.page?.total ?? recentFailures.value.length
  }
  trends.value = results[6].status === 'fulfilled' ? (results[6].value ?? null) : null
  loading.value = false
}
onMounted(load)

// ---- 在线实时统计(独立接口, 15s 轮询): UV 按登录用户/IP 去重, PV=窗口内页面访问次数(不去重) ----
const online = ref<OnlineOverview | null>(null)
let onlineTimer: number | undefined
async function loadOnline(): Promise<void> {
  try {
    online.value = await manageApi.system.onlineOverview()
  } catch {
    /* 轮询失败静默, 等下次 */
  }
}
onMounted(() => {
  void loadOnline()
  onlineTimer = window.setInterval(() => void loadOnline(), 15_000)
})
onUnmounted(() => {
  if (onlineTimer !== undefined) window.clearInterval(onlineTimer)
})

// ---- 今日/近7天访问用户明细: 切换时拉取一次, 排序(在播→在线→最近活跃)由后端保证 ----
const dailySessions = ref<OnlineSession[]>([])
const dailyError = ref('')
async function loadDaily(days: number): Promise<void> {
  // 先清空再拉取: 不沿用上一时间段的明细(切换瞬间与失败时都以空态呈现, 避免数据错标)
  dailySessions.value = []
  dailyError.value = ''
  try {
    const resp = await manageApi.system.onlineDailySessions(days)
    dailySessions.value = resp.sessions
  } catch (e) {
    dailyError.value = e instanceof Error ? e.message : '明细加载失败'
  }
}

function fmtCount(n: number): string {
  if (n >= 10000) return `${(n / 10000).toFixed(1)}万`
  return String(n)
}
/** 会话访问过的页面(新数据用 paths 多值, 旧数据回落到单值 path) */
function pathsOf(s: OnlineSession): string[] {
  if (s.paths && s.paths.length) return s.paths
  return s.path ? [s.path] : []
}

/** 机器人请求按原因分布(悬停显示): 合计 = 今日机器人请求 PV */
const BOT_REASON_LABEL: Record<string, string> = {
  ua: 'UA 关键词',
  webdriver: '无头浏览器',
  header: '缺浏览器头',
  datacenter: '机房 IP',
  behavior: '行为异常'
}
const botBreakdown = computed(() => {
  const m = online.value?.today?.botReasons
  if (!m) return ''
  return Object.entries(m)
    .sort((a, b) => b[1] - a[1])
    .map(([k, v]) => `${BOT_REASON_LABEL[k] ?? k}：${v}`)
    .join('\n')
})

function shortUa(ua: string): string {
  const s = ua.replace(/\s+/g, ' ').trim()
  return s.length > 36 ? `${s.slice(0, 36)}…` : s
}
function userLabel(s: { uid?: number; username?: string }): string {
  const name = (s.username ?? '').trim()
  if (name) return name
  return s.uid && s.uid > 0 ? `用户 #${s.uid}` : '游客'
}

/** 时间范围: 近 30 分钟活跃 / 今日 / 近7天 */
const timeFilter = ref<'live' | 'today' | 'week'>('live')
function switchTime(t: 'live' | 'today' | 'week'): void {
  if (timeFilter.value === t) return
  timeFilter.value = t
  if (t !== 'live') void loadDaily(t === 'week' ? 7 : 1)
}

/** 在线/在播放分开显示: 状态筛选 tab */
const statusFilter = ref<'all' | 'watching' | 'online'>('all')

// 在线明细两组 segment 页签数据源(D②: 手写胶囊迁 ManageTabs, 切换逻辑 switchTime/statusFilter 不动);
// 文案与 value 与原手写版逐字一致, 泛型收窄保证 emit 值可直接喂 switchTime/回填 ref
const TIME_TABS: TabItem<'live' | 'today' | 'week'>[] = [
  { value: 'live', label: '近 30 分钟' },
  { value: 'today', label: '今日' },
  { value: 'week', label: '近 7 天' }
]
const STATUS_TABS: TabItem<'all' | 'watching' | 'online'>[] = [
  { value: 'all', label: '全部' },
  { value: 'watching', label: '在播放' },
  { value: 'online', label: '在线' }
]
const filteredSessions = computed(() => {
  const base = timeFilter.value === 'live' ? online.value?.sessions ?? [] : dailySessions.value
  if (statusFilter.value === 'all') return base
  // 按三态筛选: "在线"不能混入已离线的行(历史明细里 30 分钟窗口外的会话)
  const want = statusFilter.value === 'watching' ? 'watching' : 'online'
  return base.filter((s) => sessionState(s, timeFilter.value !== 'live') === want)
})

// ---- 在线明细分页: 每页 10 条; 切换时间/状态回到第 1 页, 数据收缩时钳制页码
// (§C8#3 收口 useClientPagedList: 切片+末页钳制样板单点化, 筛选回页仍由本件 watch 负责) ----
const PAGE_SIZE = 10
const { page, paged: pagedSessions } = useClientPagedList(filteredSessions, PAGE_SIZE)
watch([timeFilter, statusFilter], () => {
  page.value = 1
})

/** 会话状态三态: 在播(绿) / 在线(蓝) / 已离线(灰, 仅历史明细) */
function sessionState(s: OnlineSession, historical: boolean): 'watching' | 'online' | 'offline' {
  // 历史(今日/近7天): 服务端 online 为 true 才算在线 —— 缺省与明确 false 都判已离线
  // (服务端曾因 omitempty 丢掉 false, 按 !== true 判定对两种线上形态都成立);
  // 实时明细无 online 字段(30 分钟窗口内), 均视为在线。
  if (historical) {
    if (s.online !== true) return 'offline'
  } else if (s.online === false) {
    return 'offline'
  }
  if (s.watching) return 'watching'
  return 'online'
}

/** 会话状态展示三件套（文字 / 颜色 / 圆点）: 与 sessionState 同源 */
function stOf(s: OnlineSession): 'watching' | 'online' | 'offline' {
  return sessionState(s, timeFilter.value !== 'live')
}
function stText(s: OnlineSession): string {
  const st = stOf(s)
  return st === 'watching' ? '在播放' : st === 'offline' ? '已离线' : '在线'
}
function stClass(s: OnlineSession): string {
  const st = stOf(s)
  return st === 'watching'
    ? 'text-[var(--jc-success)]'
    : st === 'offline'
      ? 'text-[var(--jc-text-muted)]'
      : 'text-[var(--jc-info)]'
}
function stDot(s: OnlineSession): string {
  const st = stOf(s)
  return st === 'watching'
    ? 'bg-[var(--jc-success)]'
    : st === 'offline'
      ? 'bg-[var(--jc-text-muted)]'
      : 'bg-[var(--jc-info)]'
}
/** 列 key 取值（TableCellCol 的 key 被收窄成字段名联合，比较任意字符串需先还原成 string） */
function colKey(col: { key: string }): string {
  return col.key
}

interface DashCard {
  label: string
  value: string | number
  icon: string
  tone: ManageCardTone
  to?: string
  sparkline?: number[]
  delta?: string
  deltaDir?: 'up' | 'down' | 'neutral'
}
const cards = computed<DashCard[]>(() => {
  if (!data.value) return []
  const d = data.value
  return [
    { label: '影片总数', value: d.filmCount ?? 0, icon: 'film', tone: 'purple' },
    {
      label: '今日新增',
      value: d.todayNew ?? 0,
      icon: 'plus',
      tone: 'warning',
      sparkline: newFilmSpark.value.length >= 2 ? newFilmSpark.value : undefined,
      delta: todayNewDelta.value?.text,
      deltaDir: todayNewDelta.value?.dir
    },
    { label: '近 7 天新增', value: d.weekNew ?? 0, icon: 'film', tone: 'info' },
    { label: '启用采集源', value: d.collectCount ?? 0, icon: 'magic', tone: 'brand' },
    { label: '定时任务', value: d.cronCount ?? 0, icon: 'clock', tone: 'success' },
    {
      label: '待补采页',
      value: d.pendingFails ?? 0,
      icon: 'refresh',
      tone: 'danger',
      to: '/manage/collect/failures'
    },
    {
      label: '7 天异常事件',
      value: teleOv.value?.errorCount ?? '—',
      icon: 'info',
      tone: 'danger',
      to: '/manage/telemetry',
      sparkline: errorSpark.value.length >= 2 ? errorSpark.value : undefined
    },
    {
      label: 'API 平均耗时(7天)',
      value: teleOv.value ? `${Math.round(teleOv.value.avgApiMs)}ms` : '—',
      icon: 'chart',
      tone: 'cyan',
      to: '/manage/telemetry'
    }
  ]
})
const onlineHint = computed(() => {
  if (timeFilter.value === 'live') return '近 30 分钟有活动算在线 · 15s 自动刷新'
  if (timeFilter.value === 'today') return '今日访问用户 · 在播/在线优先'
  return '近 7 天访问用户 · 在播/在线优先'
})

/** 在线明细行（ManageTable 行 key 用复合键 sid|ip，避免同 sid 不同 IP 冲突） */
interface SessionRow extends OnlineSession {
  _rk: string
}
const sessionRows = computed<SessionRow[]>(() =>
  (pagedSessions.value as OnlineSession[]).map((s) => ({ ...s, _rk: `${s.sid}|${s.ip}` }))
)
const sessionColumns: Column<SessionRow>[] = [
  { key: 'ip', label: 'IP / 归属地', width: '160px' },
  { key: 'user', label: '用户', width: '100px' },
  { key: 'state', label: '状态', width: '84px' },
  { key: 'visits', label: '访问次数', width: '88px' },
  { key: 'paths', label: '页面', width: '200px' },
  { key: 'ua', label: '浏览器', width: '200px' },
  { key: 'firstSeen', label: '进入时间', width: '110px' },
  { key: 'lastSeen', label: '最近活跃', width: '110px' }
]

/** 热点 / 收藏 Top5 → ManageRankList（设计稿 .rank-row）items */
const hotFilmItems = computed<ManageRankItem[]>(() =>
  hotFilms.value.map((f) => ({
    key: f.mid,
    name: f.name,
    value: `${fmtCount(f.count)} 次`,
    cover: f.cover,
    to: { path: '/filmDetail', query: { link: String(f.mid) } }
  }))
)
const favoritedItems = computed<ManageRankItem[]>(() =>
  mostFavorited.value.map((f) => ({
    key: f.mid,
    name: f.name,
    value: `${fmtCount(f.count)} 收藏`,
    cover: f.cover,
    to: { path: '/filmDetail', query: { link: String(f.mid) } }
  }))
)

const RUN_STATE_TEXT: Record<string, string> = {
  running: '运行中',
  success: '成功',
  failed: '失败',
  canceled: '已取消'
}
/** 最近任务 items：任务名 + 「状态 · 时间」 */
const recentRunItems = computed<ManageRankItem[]>(() =>
  recentRuns.value.map((r) => ({
    key: r.id,
    name: r.name,
    value: `${RUN_STATE_TEXT[r.status] ?? r.status}${r.startedAt ? ` · ${formatShortDateTime(r.startedAt)}` : ''}`
  }))
)
/** 失败采集 items：来源 + 页码 + 失败时间 */
const failureItems = computed<ManageRankItem[]>(() =>
  recentFailures.value.map((f) => ({
    key: f.id,
    name: `${f.sourceId} · 第 ${f.pageNo} 页`,
    value: f.createdAt ? formatDateTime(f.createdAt) : ''
  }))
)

// ---- 趋势数据派生：PV 趋势条 / sparkline 序列 / 环比 delta ----
interface PvBar {
  date: string
  label: string
  pv: number
  /** 相对本窗口最大值的百分比高度（最小 2%） */
  pct: number
}
const pvBars = computed<PvBar[]>(() => {
  const pts = trends.value?.pv ?? []
  if (!pts.length) return []
  const max = Math.max(1, ...pts.map((p) => p.count))
  return pts.map((p) => ({
    date: p.date,
    label: p.date.slice(5),
    pv: p.count,
    pct: Math.max(2, Math.round((p.count / max) * 100))
  }))
})
const newFilmSpark = computed<number[]>(() => (trends.value?.newFilms ?? []).map((p) => p.count))
const errorSpark = computed<number[]>(() => (trends.value?.errors ?? []).map((p) => p.count))

/** 今日新增 vs 昨日 环比：昨日为 0 时不给（避免除零造出假的「+100%」） */
const todayNewDelta = computed<{ text: string; dir: 'up' | 'down' | 'neutral' } | null>(() => {
  const pts = trends.value?.newFilms ?? []
  if (pts.length < 2) return null
  const today = pts[pts.length - 1]!.count
  const yest = pts[pts.length - 2]!.count
  if (yest <= 0) return null
  const pct = Math.round(((today - yest) / yest) * 1000) / 10
  if (pct === 0) return { text: '较昨日持平', dir: 'neutral' }
  return pct > 0
    ? { text: `+${pct}% 较昨日`, dir: 'up' }
    : { text: `${pct}% 较昨日`, dir: 'down' }
})
</script>

<template>
  <div class="flex min-h-0 flex-col gap-[var(--jc-space-6)]">
    <!-- loading 骨架 -->
    <div v-if="loading" class="grid grid-cols-1 md:grid-cols-3 gap-[var(--jc-space-4)]">
      <BaseSkeleton v-for="i in 3" :key="i" shape="rect" :height="'120px'" />
    </div>

    <!-- 错误 -->
    <BaseEmpty v-else-if="error" :title="error" :description="'点击右上角刷新重试'" />

    <!-- 统计卡 (真实数据): 紧凑布局, 提升信息密度 -->
    <div v-else class="grid grid-cols-2 md:grid-cols-3 xl:grid-cols-4 gap-[var(--jc-space-3)]">
      <ManageCard
        v-for="c in cards"
        :key="c.label"
        :as="c.to ? RouterLink : 'article'"
        :to="c.to"
        :label="c.label"
        :value="c.value"
        :icon="c.icon"
        :tone="c.tone"
        :link="!!c.to"
        :sparkline="c.sparkline"
        :delta="c.delta"
        :delta-dir="c.deltaDir"
        :class="c.to ? 'hover:bg-elevated transition-colors' : ''"
      />
    </div>

    <!-- 近 7 天访问趋势（后端 /manage/dashboard/trends 的 pv 按天序列；设计稿 .bars） -->
    <ManagePanel v-if="!loading && !error && pvBars.length" title="近 7 天访问趋势" desc="PV（页面访问次数，时段内不去重）">
      <div class="jc-bars" role="img" :aria-label="`近 ${pvBars.length} 天 PV 柱状图`">
        <div
          v-for="(b, i) in pvBars"
          :key="b.date"
          class="jc-bars__col"
          :class="{ 'jc-bars__col--on': i === pvBars.length - 1 }"
          :style="{ height: b.pct + '%' }"
          :title="`${b.date} · PV ${b.pv}`"
        />
      </div>
      <div class="jc-bars-x">
        <span v-for="b in pvBars" :key="b.date">{{ b.label }}</span>
      </div>
    </ManagePanel>

    <!-- 在线统计: 客户端 30s 心跳, 30 分钟内有过活动算在线; UV 登录按 uid / 游客按 IP 去重 -->
    <section v-if="!loading && !error" class="flex flex-col gap-[var(--jc-space-3)]">
      <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-[var(--jc-space-3)]">
        <ManageCard :value="online?.uv ?? '—'" label="活跃人数（UV · 30分钟）" icon="eye" tone="success" />
        <ManageCard :value="online?.pv ?? '—'" label="页面访问（PV · 30分钟）" icon="menu" tone="info" />
        <ManageCard :value="online?.watching ?? '—'" label="正在观看" icon="play" tone="brand" />
        <ManageCard :value="online?.bots ?? '—'" label="机器人来源（30分钟）" icon="eye" tone="purple" />
      </div>

      <!-- 今日累计: 自然日滚动, 与实时并列为运营日报维度 -->
      <div class="flex items-center gap-2">
        <span class="text-xs text-secondary whitespace-nowrap">今日累计</span>
        <div class="h-px flex-1 bg-[var(--jc-border-default)]" />
      </div>
      <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-[var(--jc-space-3)]">
        <ManageCard :value="online?.today?.uv ?? '—'" label="今日人数（UV）" icon="user" tone="purple" />
        <ManageCard :value="online?.today?.pv ?? '—'" label="今日访问（PV）" icon="refresh" tone="cyan" />
        <ManageCard :value="online?.today?.peak ?? '—'" label="今日峰值活跃" icon="chart" tone="warning" />
        <ManageCard :value="online?.today?.botPV ?? '—'" icon="clock" tone="neutral">
          <template #default>
            <span class="text-secondary text-xs" :title="botBreakdown || '今日暂无机器人请求'">机器人请求 PV{{ online?.today?.botReasons ? ' ⓘ' : '' }}</span>
            <span class="text-[length:var(--jc-fs-lg)] md:text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-black)] tabular-nums truncate">{{ online?.today?.botPV ?? '—' }}</span>
          </template>
        </ManageCard>
      </div>

      <!-- 在线明细（设计稿：面板卡 + ManageTable）: 最近活跃倒序, 30min 无心跳自动消失; 可筛选"在播放/在线"分开查看 -->
      <ManagePanel title="在线明细" :desc="onlineHint" class="gap-[var(--jc-space-3)]">
        <template #actions>
          <!-- 时间范围: 实时 / 今日 / 近7天 -->
          <ManageTabs
            variant="segment"
            :model-value="timeFilter"
            :tabs="TIME_TABS"
            @update:model-value="switchTime"
          />
          <!-- 状态筛选: 全部 / 在播放 / 在线 -->
          <ManageTabs
            variant="segment"
            :model-value="statusFilter"
            :tabs="STATUS_TABS"
            @update:model-value="statusFilter = $event"
          />
        </template>
        <ManageTable
          v-if="filteredSessions.length"
          :columns="sessionColumns"
          :rows="sessionRows"
          row-key="_rk"
          :total="filteredSessions.length"
          :page-size="PAGE_SIZE"
          :fit="false"
          v-model:current="page"
        >
          <template #cell="{ row, col }">
            <template v-if="colKey(col) === 'ip'">
              <span class="inline-block tabular-nums">{{ row.ip || '—' }}</span>
              <span v-if="row.ipRegion" class="block text-xs text-muted">{{ row.ipRegion }}</span>
            </template>
            <span v-else-if="colKey(col) === 'user'" class="block truncate text-secondary">{{ userLabel(row) }}</span>
            <span v-else-if="colKey(col) === 'state'" class="inline-flex items-center gap-1 text-xs" :class="stClass(row)">
              <span class="w-1.5 h-1.5 rounded-full" :class="stDot(row)" />
              {{ stText(row) }}
            </span>
            <span v-else-if="colKey(col) === 'visits'" class="tabular-nums text-secondary">{{ row.visits ?? '—' }}</span>
            <span
              v-else-if="colKey(col) === 'paths'"
              class="block max-w-[220px] truncate text-secondary"
              :class="{ 'cursor-help': pathsOf(row).length > 0 }"
              :title="pathsOf(row).length ? pathsOf(row).join(String.fromCharCode(10)) : undefined"
            >{{ pathsOf(row).length ? pathsOf(row).join('、') : '—' }}</span>
            <span v-else-if="colKey(col) === 'ua'" class="block max-w-[180px] truncate text-secondary" :title="row.ua">
              {{ shortUa(row.ua ?? '') }}
            </span>
            <span v-else-if="colKey(col) === 'firstSeen'" class="tabular-nums text-secondary">
              {{ formatShortDateTime(row.firstSeen * 1000) }}
            </span>
            <span v-else class="tabular-nums text-secondary">{{ formatShortDateTime(row.lastSeen * 1000) }}</span>
          </template>
        </ManageTable>
        <BaseEmpty
          v-if="filteredSessions.length === 0"
          :title="dailyError ? `明细加载失败：${dailyError}` : (statusFilter === 'all' ? (timeFilter === 'live' ? '近 30 分钟无访问' : (timeFilter === 'today' ? '今日暂无访问' : '近 7 天暂无访问')) : '该状态下暂无会话')"
          :description="dailyError ? '点击右上角「刷新」重试' : (timeFilter === 'live' ? '30 分钟内有过访问就会出现在这里' : '在播/在播放的用户会优先展示在前面')"
        />
      </ManagePanel>
    </section>

    <!-- 内容热度: 埋点访问量(近7天)与收藏量 Top5, 点击跳影片详情 -->
    <section v-if="!loading && !error" class="grid md:grid-cols-2 gap-[var(--jc-space-4)]">
      <ManagePanel title="热点视频 Top 5">
        <template #actions>
          <RouterLink to="/manage/telemetry" class="text-xs text-link hover:underline">查看全部</RouterLink>
        </template>
        <ManageRankList v-if="hotFilms.length" :items="hotFilmItems" />
        <BaseEmpty v-else title="暂无热点数据" description="近 7 天无影片访问埋点" />
      </ManagePanel>
      <ManagePanel title="收藏最多 Top 5">
        <template #actions>
          <RouterLink to="/manage/telemetry" class="text-xs text-link hover:underline">查看全部</RouterLink>
        </template>
        <ManageRankList v-if="mostFavorited.length" :items="favoritedItems" />
        <BaseEmpty v-else title="暂无收藏数据" description="尚无用户收藏影片" />
      </ManagePanel>
    </section>

    <!-- 最近任务 / 待补采失败（设计稿仪表盘两个列表面板；数据来自任务中心台账与失败台账，各自容错） -->
    <section v-if="!loading && !error" class="grid md:grid-cols-2 gap-[var(--jc-space-4)]">
      <ManagePanel title="最近任务">
        <template #actions>
          <RouterLink to="/manage/tasks" class="text-xs text-link hover:underline">任务中心</RouterLink>
        </template>
        <ManageRankList v-if="recentRuns.length" :items="recentRunItems" />
        <BaseEmpty v-else title="暂无任务记录" description="任务执行后会出现在这里" />
      </ManagePanel>
      <ManagePanel title="失败采集">
        <template #actions>
          <RouterLink to="/manage/collect/failures" class="text-xs text-link hover:underline">全部{{ failuresTotal ? ` (${failuresTotal})` : '' }}</RouterLink>
        </template>
        <ManageRankList v-if="recentFailures.length" :items="failureItems" />
        <BaseEmpty v-else title="暂无待补采页" description="采集全部成功时会显示为空" />
      </ManagePanel>
    </section>

  </div>
</template>

<style scoped>
/* 设计稿 .bars：按天 PV 柱状图（末柱高亮 action 色） */
.jc-bars {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  height: 150px;
  padding-top: 8px;
}
.jc-bars__col {
  flex: 1;
  border-radius: 6px 6px 3px 3px;
  background-image: linear-gradient(180deg, var(--jc-action-soft), transparent);
  box-shadow: inset 0 0 0 1px var(--jc-action-soft);
}
.jc-bars__col--on {
  background-image: linear-gradient(180deg, var(--jc-action), var(--jc-action-soft));
  box-shadow: 0 -10px 26px -8px var(--jc-action-ring);
}
.jc-bars-x {
  display: flex;
  gap: 8px;
  margin-top: var(--jc-space-2);
}
.jc-bars-x span {
  flex: 1;
  text-align: center;
  font-size: var(--jc-fs-badge);
  color: var(--jc-text-muted);
}
</style>
