<script setup lang="ts">
/**
 * 埋点监控 / 异常诊断 看板
 *
 * 数据源:
 *   GET /manage/telemetry/overview        概览
 *   GET /manage/telemetry/events          错误列表 (type=error)
 *   GET /manage/telemetry/hot-films       热点视频 (按访问量)
 *   GET /manage/telemetry/most-favorited  收藏最多
 *   GET /manage/telemetry/api-perf        API 性能 (type=api, P50/95/99)
 *
 * 操作:
 *   - 时间窗口切换 (1d / 7d / 30d，ManageTabs) → 重拉所有指标
 *   - 刷新当前页走顶栏的全局刷新图标（页面内不再有刷新按钮）
 *   - 错误行可展开 stack / extra（ManageTable expandable）
 */
import { computed, onMounted, ref, watch } from 'vue'
import * as telemetryApi from '@/api/manage/telemetry'
import type {
  OverviewResp,
  TelemetryEventRow,
  FilmStat,
  ApiPerfItem,
  IssueStatusFilter
} from '@/api/manage/telemetry'
import ManageCard from '@/components/manage/ManageCard.vue'
import ManagePageHeader from '@/components/manage/ManagePageHeader.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageTable from '@/components/manage/ManageTable.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import ManageRankList from '@/components/manage/ManageRankList.vue'
import type { ManageRankItem } from '@/components/manage/ManageRankList.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import ManageTabs from '@/components/manage/ManageTabs.vue'
import type { TabItem } from '@/components/manage/ManageTabs.vue'
import StatusTag from '@/components/manage/StatusTag.vue'
import type { StatusMap } from '@/components/manage/StatusTag.vue'
import { openManageDialog } from '@/composables/useManageDialog'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { formatDateTime } from '@/utils/format'
import TelemetryResolveDialog from './TelemetryResolveDialog.vue'

const PAGE_SIZE = 100
const days = ref<number>(7)
const overview = ref<OverviewResp | null>(null)
const errors = ref<TelemetryEventRow[]>([])
/** 服务端状态过滤后的总数(供计数徽标与「加载更多」), 与已加载行数解耦 */
const total = ref(0)
const hotFilms = ref<FilmStat[]>([])
const mostFavorited = ref<FilmStat[]>([])
const apiPerf = ref<ApiPerfItem[]>([])
const loading = ref(false)
const error = ref('')
const expandedKeys = ref<Array<string | number>>([])

const DAYS_OPTIONS = [
  { value: 1, label: '近 1 天' },
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' }
]

/** 时间窗口切页签（设计稿顶栏 .mseg 形态 —— 原为下拉选择） */
const DAYS_TABS: TabItem<number>[] = DAYS_OPTIONS.map((o) => ({ value: o.value, label: o.label }))

/** issueStatus → StatusTag 词汇表(状态值→文案/variant 统一走 StatusTag) */
const ISSUE_STATUS_MAP: StatusMap = {
  unresolved: { label: '未处理', variant: 'danger' },
  reopened: { label: '已重启', variant: 'warning' },
  resolved: { label: '已解决', variant: 'success' },
  expired: { label: '已过期', variant: 'default' }
}

/** 请求序号: 快速切换时间窗/筛选时只采纳最后一次请求的结果, 旧慢响应丢弃 */
let reqSeq = 0

async function loadAll(append = false): Promise<void> {
  const seq = ++reqSeq
  if (!append) error.value = ''
  loading.value = true
  const offset = append ? errors.value.length : 0
  try {
    const [ov, errs, hf, mf, ap] = await Promise.all([
      telemetryApi.overview(days.value),
      telemetryApi.listEvents({ type: 'error', days: days.value, limit: PAGE_SIZE, offset, status: statusFilter.value }),
      telemetryApi.hotFilms(days.value, 10),
      telemetryApi.mostFavorited(10),
      telemetryApi.apiPerf(days.value, 10)
    ])
    if (seq !== reqSeq) return // 已被更新的请求取代
    overview.value = ov
    const rows = errs.rows ?? []
    errors.value = append ? [...errors.value, ...rows] : rows
    total.value = errs.total ?? errors.value.length
    hotFilms.value = hf ?? []
    mostFavorited.value = mf ?? []
    apiPerf.value = ap ?? []
  } catch (e) {
    if (seq !== reqSeq) return
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}

function fmtMs(v: number): string {
  if (v >= 1000) return (v / 1000).toFixed(2) + 's'
  return Math.round(v) + 'ms'
}

/** 1234 → "1.2k", < 1000 原样 */
function fmtCount(v: number): string {
  if (v >= 1000) return (v / 1000).toFixed(1).replace(/\.0$/, '') + 'k'
  return String(v)
}

// 错误行展开：ManageTable expandable 受控 expandedKeys（row-key = id）
function isRowExpanded(id: number): boolean {
  return expandedKeys.value.includes(id)
}

/** extra 是 JSON 字符串. 解析成 (key, prettyValue) 数组, stack 这种含 \n 的渲成多行. */
function parsedExtraEntries(raw: string): Array<[string, string]> {
  if (!raw) return []
  try {
    const obj = JSON.parse(raw) as Record<string, unknown>
    return Object.entries(obj).map(([k, v]) => {
      let s: string
      if (typeof v === 'string') {
        s = v
      } else {
        try {
          s = JSON.stringify(v, null, 2)
        } catch {
          s = String(v)
        }
      }
      return [k, s] as [string, string]
    })
  } catch {
    // 不是合法 JSON 就当一整行 raw 展示
    return [['raw', raw]]
  }
}

/** ============ 问题闭环 ============ */
const statusFilter = ref<IssueStatusFilter>('active')
const STATUS_OPTIONS: Array<{ value: IssueStatusFilter; label: string }> = [
  { value: 'active', label: '活跃 (未解决 + 重启)' },
  { value: 'reopened', label: '已重启 (解决后 24h 仍出现)' },
  { value: 'resolved', label: '已解决 (≤30天)' },
  { value: 'expired', label: '过期 (>30天)' },
  { value: 'all', label: '全部' }
]

// 标记解决: 函数化弹窗(表单含独立校验/提交 → openManageDialog, 内容组件自治), 成功后重拉列表
async function openResolve(row: TelemetryEventRow): Promise<void> {
  const done = await openManageDialog<boolean>({
    title: '标记问题已解决',
    component: TelemetryResolveDialog,
    props: { row },
    mobileMode: 'sheet'
  })
  if (!done) return
  void loadAll()
}

// 撤销解决: confirm + silent 请求 + 单点提示统一走 useAsyncAction
const { busy, run } = useAsyncAction()
const undoingId = ref<number | null>(null)

async function undoResolve(row: TelemetryEventRow): Promise<void> {
  undoingId.value = row.id
  try {
    await run({
      confirm: {
        title: '撤销已解决',
        desc: '撤销后此问题重回未解决列表, 继续累计计数.'
      },
      action: () =>
        telemetryApi.unresolveIssue(
          { category: row.category, path: row.path, label: row.label },
          { silent: true }
        ),
      successMsg: '已撤销，问题重回未解决列表',
      after: () => loadAll()
    })
  } finally {
    undoingId.value = null
  }
}

/** 未知影片兜底: 影片已从 search 索引清除时服务端只有 mid+count, 避免渲染空白行 */
function filmName(f: FilmStat): string {
  return f.name || `未知影片 (mid:${f.mid})`
}

/** 错误表列（ManageTable，设计稿 .tbl）：序号由展开列承担，描述列最宽 */
const errorColumns: Column<TelemetryEventRow>[] = [
  { key: 'serverTs', label: '时间', width: '150px' },
  { key: 'issueStatus', label: '状态', width: '100px' },
  { key: 'category', label: '分类', width: '90px' },
  { key: 'path', label: '路径', width: '170px' },
  { key: 'value', label: '累计次数', width: '90px', align: 'right' },
  { key: 'label', label: '描述' }
]

/** 排行榜 items（ManageRankList，设计稿 .rank-row） */
const hotFilmItems = computed<ManageRankItem[]>(() =>
  hotFilms.value.map((f) => ({
    key: f.mid,
    name: filmName(f),
    value: `${fmtCount(f.count)} 次`,
    cover: f.cover,
    to: { path: '/filmDetail', query: { link: String(f.mid) } }
  }))
)
const favoritedItems = computed<ManageRankItem[]>(() =>
  mostFavorited.value.map((f) => ({
    key: f.mid,
    name: filmName(f),
    value: `${fmtCount(f.count)} 收藏`,
    cover: f.cover,
    to: { path: '/filmDetail', query: { link: String(f.mid) } }
  }))
)
const apiPerfItems = computed<ManageRankItem[]>(() =>
  apiPerf.value.map((a) => ({
    key: a.action,
    name: a.action,
    value: `P50 ${fmtMs(a.p50)} · P95 ${fmtMs(a.p95)} · P99 ${fmtMs(a.p99)}`
  }))
)

onMounted(() => void loadAll())
// 注意不能把 loadAll 直接作为 watch 回调: 新值会被当成 append 参数
watch(days, () => void loadAll())
watch(statusFilter, () => void loadAll())
</script>

<template>
  <div class="flex flex-1 min-h-0 flex-col gap-[var(--jc-space-5)]">
    <ManagePageHeader class="shrink-0">
      <template #actions>
        <ManageTabs
          variant="segment"
          :model-value="days"
          :tabs="DAYS_TABS"
          @update:model-value="days = $event"
        />
      </template>
    </ManagePageHeader>

    <!-- 初次加载骨架: 加载中不渲染空态文案, 与「确实没数据」区分 -->
    <template v-if="!overview && !error">
      <div class="grid grid-cols-2 md:grid-cols-4 gap-[var(--jc-space-4)]">
        <BaseSkeleton v-for="i in 4" :key="i" shape="rect" height="84px" />
      </div>
      <BaseSkeleton shape="rect" height="260px" />
    </template>

    <!-- 加载失败: 与空态区分, 提供重试 -->
    <BaseEmpty
      v-else-if="error"
      :title="`加载失败：${error}`"
      description="网络或服务端异常, 请稍后重试"
    >
      <template #action>
        <ManageButton variant="outline" @click="loadAll()">重试</ManageButton>
      </template>
    </BaseEmpty>

    <template v-else>
      <!-- 顶部数字卡（唯一口径：ManageCard = 仪表盘统计卡形态） -->
      <section class="grid grid-cols-2 md:grid-cols-4 gap-[var(--jc-space-4)]">
        <ManageCard :value="overview?.pv ?? '-'" label="PV" icon="eye" tone="purple" />
        <ManageCard :value="overview?.uv ?? '-'" label="UV (sessions)" icon="user" tone="success" />
        <ManageCard
          :value="overview?.errorCount ?? '-'"
          label="错误数"
          icon="info"
          tone="danger"
          :danger="(overview?.errorCount ?? 0) > 0"
        />
        <ManageCard
          :value="overview ? fmtMs(overview.avgApiMs) : '-'"
          label="平均 API 响应"
          icon="history"
          tone="warning"
        />
      </section>

      <!-- 错误列表：ManageTable（设计稿 .tbl；展开行 = 原 stack/extra 明细） —— 服务端 offset 加载更多，不走页码分页 -->
      <ManageTable
        :columns="errorColumns"
        :rows="errors"
        row-key="id"
        empty="暂无错误"
        expandable
        :expanded-keys="expandedKeys"
        :fit="false"
        actions-width="120px"
        @update:expanded-keys="expandedKeys = $event"
      >
        <template #toolbar>
          <h2 class="text-[length:var(--jc-fs-md)] font-[var(--jc-fw-semibold)] text-primary">
            错误 <span class="text-muted text-[length:var(--jc-fs-caption)]">({{ total || errors.length }})</span>
          </h2>
          <div class="w-[190px] shrink-0">
            <ManageSelect v-model="statusFilter" :options="STATUS_OPTIONS" aria-label="状态筛选" />
          </div>
        </template>

        <template #cell="{ row, col }">
          <span v-if="col.key === 'serverTs'" class="text-xs text-muted font-mono">
            {{ formatDateTime(row.serverTs) }}
          </span>
          <StatusTag v-else-if="col.key === 'issueStatus'" :value="row.issueStatus" :map="ISSUE_STATUS_MAP" size="xs" />
          <BaseTag v-else-if="col.key === 'category'" variant="default" size="xs">{{ row.category || row.type }}</BaseTag>
          <span v-else-if="col.key === 'path'" class="block text-xs font-mono text-secondary truncate">
            {{ row.path || '-' }}
          </span>
          <span
            v-else-if="col.key === 'value'"
            class="text-xs font-mono"
            :class="(row.value ?? 1) > 1 ? 'text-warning font-bold' : 'text-muted'"
          >{{ row.value ?? 1 }}</span>
          <span v-else class="block text-sm truncate">{{ row.label }}</span>
        </template>

        <template #expand="{ row }">
          <div class="jc-tm-extra">
            <div class="text-primary whitespace-pre-wrap break-all text-[length:var(--jc-fs-sm)]">{{ row.label }}</div>
            <div v-if="row.resolution" class="jc-tm-extra__item">
              <div class="text-muted text-xs">resolution:</div>
              <pre class="jc-tm-stack">{{ JSON.stringify(row.resolution, null, 2) }}</pre>
            </div>
            <div v-if="row.userId">user: {{ row.userId }}</div>
            <div v-if="row.platform">platform: {{ row.platform }}</div>
            <template v-if="row.extra">
              <div v-for="[k, v] in parsedExtraEntries(row.extra)" :key="k" class="jc-tm-extra__item">
                <div class="text-muted text-xs">{{ k }}:</div>
                <pre class="jc-tm-stack">{{ v }}</pre>
              </div>
            </template>
          </div>
        </template>

        <template #actions="{ row }">
          <ManageButton
            v-if="row.issueStatus === 'unresolved' || row.issueStatus === 'reopened'"
            variant="primary"
            size="sm"
            @click="openResolve(row)"
          >{{ row.issueStatus === 'reopened' ? '重标解决' : '标记解决' }}</ManageButton>
          <ManageButton
            v-else
            variant="ghost"
            size="sm"
            :loading="undoingId === row.id"
            :disabled="undoingId !== null && undoingId !== row.id"
            @click="undoResolve(row)"
          >撤销</ManageButton>
        </template>
      </ManageTable>

      <!-- 服务端状态过滤后 total 大于已加载行数时提供加载更多(每页 100 条) -->
      <div v-if="errors.length < total" class="flex justify-center">
        <ManageButton variant="ghost" :loading="loading" @click="loadAll(true)">
          加载更多 (还剩 {{ total - errors.length }})
        </ManageButton>
      </div>

      <!-- 榜单（设计稿 .rank-row）：热点视频 / 收藏最多 两列；API 性能单独一块 -->
      <div class="grid md:grid-cols-2 gap-[var(--jc-space-5)]">
        <ManagePanel title="热点视频 Top 10" desc="近窗口内访问次数">
          <ManageRankList :items="hotFilmItems" />
        </ManagePanel>
        <ManagePanel title="收藏最多 Top 10">
          <ManageRankList :items="favoritedItems" />
        </ManagePanel>
      </div>

      <ManagePanel title="API 性能 Top 10" desc="P50 / P95 / P99 响应时间">
        <ManageRankList :items="apiPerfItems" empty-text="暂无" />
      </ManagePanel>
    </template>
  </div>
</template>

<style scoped>
/* 错误行展开内容（ManageTable #expand 插槽）: 等宽小字 + 可滚动 pre */
.jc-tm-extra {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-secondary);
  font-family: var(--jc-font-mono);
}
.jc-tm-extra pre {
  white-space: pre-wrap;
  word-break: break-all;
  margin: 0;
}
.jc-tm-extra__item {
  margin-top: var(--jc-space-2);
}
.jc-tm-extra__item:first-child {
  margin-top: 0;
}
.jc-tm-stack {
  background: var(--jc-scrim);
  padding: var(--jc-space-2);
  border-radius: var(--jc-radius-sm);
  max-height: 360px;
  overflow: auto;
}
</style>
