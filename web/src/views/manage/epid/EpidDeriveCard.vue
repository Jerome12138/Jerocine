<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import type { EpidFunnelReport, EpidOverrideListResp, EpidReport } from '@/api/manage/epid'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageCard from '@/components/manage/ManageCard.vue'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import { useAsyncAction } from '@/composables/useAsyncAction'

/**
 * 集名归一（epid 派生）—— 后台单页主卡片。
 *
 * 2026-12-29 重整（用户：页面太乱、剔除管理者不关心的数据、进来就要看到指标）：
 *   · **只留 4 个结果指标**（进入即拉，不等按钮）：集级对齐率 / 片级对齐率 / 影片完整度 / 源行已归一；
 *   · 剔除的是**过程与口径细节**：每批源行数 / 时长上限 / 本轮扫过·重建·速率·预计还需 / 游标 /
 *     严格口径对照 / 期号来源分布 / 按分类对齐 / 空 epid 形态 / d 覆盖率 / 口径版本 —— 这些是调规则时看的，
 *     平时没人看（要看历史口径去 Harness 文档）。
 *   · 操作只留三颗：补缺（不动已有）/ 清空重建 / 刷新。参数用默认值（batch 500、上限 60 分钟）。
 *
 * 数据来源（都是**读快照**，秒回；不在这里现算重型查询）：
 *   · 对齐率 = `GET /manage/epid/alignment/funnel` 快照（独立于派生进度）
 *   · 完整度 / 源行覆盖 = `GET /manage/epid/report` 的 progress（写侧计数器 + 后台快照）
 * 派生任务异步执行、与采集收尾的自动触发互斥；没跑完再点「补缺」续跑（不要再点「清空重建」）。
 */
const loading = ref(false)
const loadError = ref(false)
const report = ref<EpidReport | null>(null)
const funnel = ref<EpidFunnelReport | null>(null)
const funnelError = ref('')
const { busy, run } = useAsyncAction()

/** 派生参数用默认值（2026-12-29 起页面上不再暴露这两个技术参数） */
const DERIVE_BATCH = 500
const DERIVE_TIMEOUT_MIN = 60

async function loadReport(): Promise<void> {
  try {
    report.value = await manageApi.epid.report()
    loadError.value = false
  } catch {
    loadError.value = true
  }
}

async function loadFunnel(): Promise<void> {
  funnelError.value = ''
  try {
    funnel.value = await manageApi.epid.alignmentFunnel({ silent: true })
  } catch {
    funnelError.value = '对齐率快照读取失败'
  }
}

async function loadAll(): Promise<void> {
  loading.value = true
  await Promise.all([loadReport(), loadFunnel()])
  loading.value = false
}

function pct(v: number | null | undefined): string {
  return typeof v === 'number' && Number.isFinite(v) ? `${v.toFixed(1)}%` : '—'
}

function num(v: number | null | undefined): string {
  return typeof v === 'number' && Number.isFinite(v) ? v.toLocaleString('zh-CN') : '—'
}

/** 毫秒时间戳 → "N 秒前 / N 分钟前 / N 小时前"（0 或非数 ⇒ 空串）。 */
function ago(ms: number | null | undefined): string {
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms <= 0) return ''
  const d = Math.max(0, Math.round((Date.now() - ms) / 1000))
  if (d < 60) return `${d} 秒前`
  if (d < 3600) return `${Math.round(d / 60)} 分钟前`
  return `${Math.round(d / 3600)} 小时前`
}

const prog = computed(() => report.value?.progress ?? null)

/** 对齐率快照可用（没有快照时 pending=true，不能当 0% 渲染） */
const funnelReady = computed(() => !!funnel.value && !funnel.value.pending && !!funnel.value.all)

const slotPctText = computed(() => (funnelReady.value ? pct(funnel.value!.all.slotPct) : '—'))
const mkPctText = computed(() => (funnelReady.value ? pct(funnel.value!.all.mkPct) : '—'))

/** 影片完整度（该片全部源行都已归一 / 影片总数） */
const moviePct = computed<number | null>(() => {
  const p = prog.value
  if (!p || !p.movieTotal) return null
  return (p.movieComplete * 100) / p.movieTotal
})
const moviePctText = computed(() => (moviePct.value === null ? '—' : pct(moviePct.value)))

/** 源行已归一（已派生过的源行 / 源行总数） */
const srcCoverPct = computed<number | null>(() => {
  const p = prog.value
  if (!p || !p.srcRows) return null
  return (p.derivedSrcRows * 100) / p.srcRows
})
const srcCoverText = computed(() => (srcCoverPct.value === null ? '—' : pct(srcCoverPct.value)))

/** 指标副标题：对齐率快照时间 + 口径（一行小字，不铺开成一块） */
const snapshotHint = computed(() => {
  const f = funnel.value
  if (!f || f.pending) return ''
  const t = f.computedAt ? ago(new Date(f.computedAt).getTime()) : ''
  return t ? `对齐率快照 ${t}` : ''
})

const deriving = computed(() => !!report.value?.deriving)
const modeLabel = computed(() => {
  const m = report.value?.status?.mode
  return m === 'rebuild' ? '清空重建' : '补缺'
})

function derive(mode: 'fill' | 'rebuild'): void {
  void run({
    confirm:
      mode === 'rebuild'
        ? { title: '清空重建集名归一？', okText: '清空重建', danger: true }
        : { title: '开始补缺/更新？', okText: '开始' },
    action: () =>
      manageApi.epid.deriveAll(mode, { batch: DERIVE_BATCH, timeoutMin: DERIVE_TIMEOUT_MIN }),
    successMsg: '已排队，稍后自动刷新指标',
    after: loadAll
  })
}

function refreshFunnelSnapshot(): void {
  // 触发后台单飞计算（全量 ~9 分钟）；完成后点「刷新」重取快照即可
  manageApi.epid.alignmentFunnelRefresh({ silent: true }).then(
    () => toast('success', '对齐率快照后台重算已触发（约 9 分钟），完成后点「刷新」'),
    () => toast('warning', '触发失败（可能已有重算在跑）')
  )
}

// ===== 源头校正（裁定台账）: 只读 —— 开关状态 + 统计 =====
const ov = ref<EpidOverrideListResp | null>(null)
const ovLoading = ref(false)
const ovError = ref(false)

async function loadOverrides(): Promise<void> {
  ovLoading.value = true
  ovError.value = false
  try {
    ov.value = await manageApi.epid.overridesList()
  } catch {
    ovError.value = true
  } finally {
    ovLoading.value = false
  }
}

onMounted(() => {
  void loadAll()
  void loadOverrides()
})
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <!-- ===== 结果指标（进入即拉；四张卡一眼看完） ===== -->
    <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-[var(--jc-space-3)]">
      <ManageCard :value="slotPctText" label="集级对齐率" icon="line-layers" tone="purple" />
      <ManageCard :value="mkPctText" label="片级对齐率" icon="line-film" tone="brand" />
      <ManageCard :value="moviePctText" label="影片完整度" icon="line-chart" tone="success" />
      <ManageCard :value="srcCoverText" label="源行已归一" icon="line-list" tone="cyan" />
    </div>

    <ManagePanel>
      <template #desc>
        把同一部片各源的集名归一出统一身份，供切源 / 续播定位。任务异步执行；没跑完点「补缺」续跑即可
        （不要点「清空重建」）。
      </template>
      <template #actions>
        <ManageButton variant="ghost" :disabled="busy" @click="loadAll">刷新</ManageButton>
        <ManageButton variant="primary" :loading="busy" @click="derive('fill')">补缺</ManageButton>
        <ManageButton variant="danger" :loading="busy" @click="derive('rebuild')">清空重建</ManageButton>
      </template>

      <BaseSkeleton v-if="loading && !report && !funnel" shape="rect" height="72px" />

      <div v-else class="flex flex-col gap-[var(--jc-space-3)] text-sm">
        <!-- 状态行：只回答「在跑还是闲着 / 数据多新」 -->
        <div class="flex flex-wrap items-center gap-x-[var(--jc-space-4)] gap-y-1">
          <span class="text-muted">
            状态：
            <span class="font-[var(--jc-fw-semibold)]">{{ deriving ? `正在${modeLabel}` : '空闲' }}</span>
          </span>
          <span v-if="snapshotHint" class="text-muted">{{ snapshotHint }}</span>
          <span v-if="report?.metricsAt" class="text-muted">指标更新 {{ ago(report.metricsAt) }}</span>
          <span v-if="prog && prog.movieStatStale" class="text-muted">（完整度快照后台刷新中）</span>
        </div>

        <!-- 口径一句话：让数字能被读懂，但不展开成技术说明 -->
        <p class="text-muted">
          集级 = 对齐的集槽占比（同一集在各源算出同一个身份）；片级 = 全部集都对齐的影片占比。
          完整度 = 全部源行都已归一的影片占比。
        </p>

        <!-- 对齐率快照缺失 / 读取失败时的唯一提示（其余情况指标已在上方卡片） -->
        <p v-if="funnelError" class="text-muted">⚠️ {{ funnelError }}</p>
        <p v-else-if="funnel?.pending" class="text-muted">
          还没有对齐率快照 ——
          <ManageButton size="sm" @click="refreshFunnelSnapshot">后台重算</ManageButton>
          （约 9 分钟，完成后点「刷新」）
        </p>
        <p v-else-if="funnel?.truncated" class="text-muted">⚠️ 对齐率快照本次计算被截断，结果不完整</p>
        <p v-if="loadError" class="text-muted">⚠️ 指标拉取失败，点右上角「刷新」重试</p>
      </div>
    </ManagePanel>

    <!-- ===== 源头校正（裁定台账）：只读状态与统计 ===== -->
    <ManagePanel title="源头校正" desc="规则修不动的个例由人工裁定后记在台账；生效开关打开时归一会自动套用。此处只读。">
      <BaseSkeleton v-if="ovLoading" shape="rect" height="48px" />
      <p v-else-if="ovError" class="text-sm text-muted">校正状态拉取失败（点「刷新」重试）</p>
      <div v-else-if="ov" class="flex flex-col gap-[var(--jc-space-2)] text-sm">
        <div class="flex flex-wrap items-center gap-[var(--jc-space-3)]">
          <span class="text-muted">生效开关</span>
          <span class="font-[var(--jc-fw-semibold)]">{{ ov.enabled ? '已打开' : '已关闭' }}</span>
          <span v-if="!ov.enabled" class="text-muted">（关闭时归一会忽略台账里的校正值）</span>
        </div>
        <div class="flex flex-wrap gap-x-6 gap-y-1">
          <span class="text-muted">按裁定：</span>
          <span v-for="s in ov.stats.byVerdict" :key="s.name" class="mr-3">{{ s.name }}={{ s.n }}</span>
          <span v-if="!ov.stats.byVerdict.length" class="text-muted">暂无台账</span>
        </div>
      </div>
    </ManagePanel>
  </div>
</template>
