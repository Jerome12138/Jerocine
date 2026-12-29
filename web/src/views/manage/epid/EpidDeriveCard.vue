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
 *   · 顶部 4 张结果卡（进入即拉）：集级对齐率 / 片级对齐率 / 影片完整度 / 源行已归一，
 *     卡上带数值比（对齐槽/槽、片/片、部/部、行/行）；
 *   · 「任务与进度」= **重建过程中的数据**（只派生中展示本轮读数：扫过/重建/批数/速率/已跑/预计还需）；
 *   · 「最终数据」= 稳态快照（派生行数 / 空 epid / 集覆盖率 / 身份来源分布 / 还缺多少）；
 *   · 「集名归一说明」= 作用 + 四个指标的算法一句话；
 *   · 剔除的是调规则时才看的细节：游标、每批源行数/时长上限参数、严格口径对照、按分类对齐、
 *     空 epid 形态、d 覆盖率。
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

/** 秒 → 人类可读（"1h2m" / "3m20s" / "45s"）。 */
function dur(sec: number | null | undefined): string {
  if (typeof sec !== 'number' || !Number.isFinite(sec) || sec <= 0) return '—'
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = Math.round(sec % 60)
  if (h > 0) return `${h}h${m}m`
  if (m > 0) return `${m}m${s}s`
  return `${s}s`
}

/** 毫秒时间戳 → "N 秒前 / N 分钟前 / N 小时前"（0 或非数 ⇒ 空串）。 */
function ago(ms: number | null | undefined): string {
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms <= 0) return ''
  const d = Math.max(0, Math.round((Date.now() - ms) / 1000))
  if (d < 60) return `${d} 秒前`
  if (d < 3600) return `${Math.round(d / 60)} 分钟前`
  return `${Math.round(d / 3600)} 小时前`
}

/** 卡片「数值比」文案: "9,000 / 10,000 槽"（分母 0 或缺值 ⇒ 空串, 卡上不渲染 pill）。 */
function ratioText(a: number | null | undefined, b: number | null | undefined, unit: string): string {
  if (typeof a !== 'number' || typeof b !== 'number' || !Number.isFinite(a) || !Number.isFinite(b) || b <= 0) {
    return ''
  }
  return `${num(a)} / ${num(b)} ${unit}`
}

const prog = computed(() => report.value?.progress ?? null)

/** 对齐率快照可用（没有快照时 pending=true，不能当 0% 渲染） */
const funnelReady = computed(() => !!funnel.value && !funnel.value.pending && !!funnel.value.all)

const slotPctText = computed(() => (funnelReady.value ? pct(funnel.value!.all.slotPct) : '—'))
const mkPctText = computed(() => (funnelReady.value ? pct(funnel.value!.all.mkPct) : '—'))
const slotRatio = computed(() =>
  funnelReady.value ? ratioText(funnel.value!.all.alignedSlots, funnel.value!.all.slotsTotal, '槽') : ''
)
const mkRatio = computed(() =>
  funnelReady.value ? ratioText(funnel.value!.all.mksAligned, funnel.value!.all.mksTotal, '片') : ''
)

/** 影片完整度（该片全部源行都已归一 / 影片总数） */
const moviePct = computed<number | null>(() => {
  const p = prog.value
  if (!p || !p.movieTotal) return null
  return (p.movieComplete * 100) / p.movieTotal
})
const moviePctText = computed(() => (moviePct.value === null ? '—' : pct(moviePct.value)))
const movieRatio = computed(() => ratioText(prog.value?.movieComplete, prog.value?.movieTotal, '部'))

/** 源行已归一（已派生过的源行 / 源行总数） */
const srcCoverPct = computed<number | null>(() => {
  const p = prog.value
  if (!p || !p.srcRows) return null
  return (p.derivedSrcRows * 100) / p.srcRows
})
const srcCoverText = computed(() => (srcCoverPct.value === null ? '—' : pct(srcCoverPct.value)))
const srcRatio = computed(() => ratioText(prog.value?.derivedSrcRows, prog.value?.srcRows, '行'))

/** 完整度进度条宽度（内联 style；UnoCSS 不能静态提取动态 class） */
const barWidth = computed(() => {
  const v = moviePct.value
  if (v === null) return '0%'
  return `${Math.min(100, Math.max(0, v)).toFixed(1)}%`
})

/** 还缺（完整度未满时给一行） */
const remainMovies = computed(() => {
  const p = prog.value
  if (!p || !p.movieTotal) return 0
  return Math.max(0, p.movieTotal - p.movieComplete)
})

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

/** 本轮进度读数（**只在派生中展示**；空闲时这些内存计数是陈旧 0，不能当现状渲染） */
const runInfo = computed(() => {
  const st = report.value?.status
  if (!st || !report.value?.deriving) return null
  return {
    phase: st.hotPhase ? '热门趟' : '长尾趟',
    scanned: st.scanned,
    rebuilt: st.rebuilt,
    batches: st.batches,
    scanRate: st.scanRate,
    rebuildRate: st.rebuildRate,
    elapsed: dur(st.elapsedSec),
    eta: dur(prog.value?.etaSec)
  }
})

/** 身份来源分布（self/bridge/anchor/none → 中文；空 = 没算过） */
const FROM_SRC_LABEL: Record<string, string> = {
  self: '自带期号',
  bridge: '他源桥接',
  anchor: '锚点推算',
  none: '推不出'
}
const fromSrcRows = computed<{ name: string; n: number }[]>(() => {
  const m = report.value?.byFromSrc
  if (!m) return []
  return Object.entries(m).map(([k, n]) => ({ name: FROM_SRC_LABEL[k] ?? k, n }))
})

/** 集覆盖率（§6.1 口径：派生行数 / Σ episodes_json 集数） */
const coverageText = computed(() => {
  const c = report.value?.coverage
  if (!c) return report.value?.coverageError || '—'
  return `${pct(c.pct)}（${num(c.derivedRows)} / ${num(c.sourceEpisodes)} 集）`
})

function derive(mode: 'fill' | 'rebuild'): void {
  void run({
    confirm:
      mode === 'rebuild'
        ? {
            title: '清空重建集名归一？',
            desc:
              '先清空派生表再全量重算（规则升级后用）。\n重建期间出参没有集身份，各端自动回退实时解析，不影响播放；指标会先归零再涨回来。',
            okText: '清空重建',
            danger: true
          }
        : {
            title: '开始补缺 / 更新？',
            desc:
              '补齐、更新「集内容变过」的源行，不动已有结果；与采集收尾的自动触发互斥。\n一次最多跑 60 分钟，没跑完可再点一次续跑（已完成的不会丢）。',
            okText: '开始'
          },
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

/** 右上角「刷新」：指标 + 源头校正一起重拉（校正失败提示里写的就是点它重试）。 */
function refreshAll(): void {
  void loadAll()
  void loadOverrides()
}
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <!-- ===== 结果指标（进入即拉；四张卡一眼看完；卡上带数值比） ===== -->
    <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-[var(--jc-space-3)]">
      <ManageCard
        :value="slotPctText"
        label="集级对齐率"
        icon="line-layers"
        tone="purple"
        :delta="slotRatio"
        delta-dir="neutral"
      />
      <ManageCard
        :value="mkPctText"
        label="片级对齐率"
        icon="line-film"
        tone="brand"
        :delta="mkRatio"
        delta-dir="neutral"
      />
      <ManageCard
        :value="moviePctText"
        label="影片完整度"
        icon="line-chart"
        tone="success"
        :delta="movieRatio"
        delta-dir="neutral"
      />
      <ManageCard
        :value="srcCoverText"
        label="源行已归一"
        icon="line-list"
        tone="cyan"
        :delta="srcRatio"
        delta-dir="neutral"
      />
    </div>

    <!-- ===== 任务与进度（重建过程中的数据） ===== -->
    <ManagePanel title="任务与进度" desc="把同一部片各源的集名归一出统一身份，供切源 / 续播定位。任务异步执行；没跑完点「补缺」续跑即可（不要点「清空重建」）。">
      <template #actions>
        <ManageButton variant="ghost" :disabled="busy" @click="refreshAll">刷新</ManageButton>
        <ManageButton variant="primary" :loading="busy" @click="derive('fill')">补缺</ManageButton>
        <ManageButton variant="danger" :loading="busy" @click="derive('rebuild')">清空重建</ManageButton>
      </template>

      <BaseSkeleton v-if="loading && !report && !funnel" shape="rect" height="72px" />

      <div v-else class="flex flex-col gap-[var(--jc-space-3)] text-sm">
        <!-- 状态行：回答「在跑还是闲着 / 数据多新」 -->
        <div class="flex flex-wrap items-center gap-x-[var(--jc-space-4)] gap-y-1">
          <span class="text-muted">
            状态：
            <span class="font-[var(--jc-fw-semibold)]">
              {{ deriving ? `正在${modeLabel}` : '空闲' }}<template v-if="runInfo"> · {{ runInfo.phase }}</template>
            </span>
          </span>
          <span v-if="snapshotHint" class="text-muted" :title="`口径版本 ${funnel?.policyVersion || '—'}`">
            {{ snapshotHint }}
          </span>
          <span v-if="report?.metricsAt" class="text-muted">指标更新 {{ ago(report.metricsAt) }}</span>
          <span v-if="prog && prog.movieStatStale" class="text-muted">（完整度快照后台刷新中）</span>
        </div>

        <!-- 完整度进度条 + 还缺多少（一眼看出「还要不要补」） -->
        <div v-if="prog && prog.movieTotal > 0">
          <div
            class="h-2 w-full overflow-hidden rounded-full bg-[var(--jc-progress-bg)]"
            role="progressbar"
            :aria-valuenow="moviePct === null ? undefined : Math.round(moviePct)"
            aria-valuemin="0"
            aria-valuemax="100"
          >
            <div class="h-full rounded-full bg-[var(--jc-info)]" :style="{ width: barWidth }" />
          </div>
          <p class="mt-1 text-muted">
            完整 {{ num(prog.movieComplete) }} / {{ num(prog.movieTotal) }} 部；还需补
            <span class="font-[var(--jc-fw-semibold)]">{{ num(remainMovies) }}</span> 部影片 ·
            <span class="font-[var(--jc-fw-semibold)]">{{ num(prog.missingSrcRows) }}</span> 个源行
            <template v-if="prog.movieStatAt > 0">（{{ ago(prog.movieStatAt) }}采样）</template>
          </p>
        </div>

        <!-- 本轮读数：只在派生中展示（空闲时内存计数是陈旧 0） -->
        <div v-if="runInfo" class="flex flex-wrap items-center gap-x-[var(--jc-space-4)] gap-y-1 text-muted">
          <span>本轮扫过 <b class="font-[var(--jc-fw-semibold)]">{{ num(runInfo.scanned) }}</b> 源行</span>
          <span>重建 <b class="font-[var(--jc-fw-semibold)]">{{ num(runInfo.rebuilt) }}</b> 源行</span>
          <span>{{ num(runInfo.batches) }} 批</span>
          <span>扫 {{ runInfo.scanRate.toFixed(1) }}/s · 重建 {{ runInfo.rebuildRate.toFixed(1) }}/s</span>
          <span>已跑 {{ runInfo.elapsed }}</span>
          <span>预计还需 {{ runInfo.eta }}</span>
        </div>
        <!-- 对齐率快照缺失 / 读取失败时的唯一提示（其余情况指标已在上方卡片） -->
        <p v-if="funnelError" class="text-muted">⚠️ {{ funnelError }}</p>
        <p v-else-if="funnel?.pending" class="text-muted">
          还没有对齐率快照 ——
          <ManageButton size="sm" @click="refreshFunnelSnapshot">后台重算</ManageButton>
          （约 9 分钟，完成后点「刷新」）
        </p>
        <p v-else-if="funnel?.truncated" class="text-muted">⚠️ 对齐率快照本次计算被截断，结果不完整</p>
        <p v-if="prog && !prog.countingAvailable" class="text-muted">
          ⚠️ 全库计数器尚未初始化（再刷新一次即可看到确切值）
        </p>
        <p v-if="loadError" class="text-muted">⚠️ 指标拉取失败，点右上角「刷新」重试</p>
      </div>
    </ManagePanel>

    <!-- ===== 最终数据（稳态快照） ===== -->
    <ManagePanel title="最终数据" desc="当前稳态快照：派生表规模、空身份、覆盖率与身份来源。">
      <BaseSkeleton v-if="loading && !report" shape="rect" height="56px" />
      <dl v-else-if="report" class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-x-[var(--jc-space-5)] gap-y-[var(--jc-space-2)] text-sm">
        <div class="min-w-0">
          <dt class="text-muted">派生行数（集身份总行数）</dt>
          <dd class="font-[var(--jc-fw-semibold)] tabular-nums">{{ num(report.derivedRows) }}</dd>
        </div>
        <div class="min-w-0">
          <dt class="text-muted">空 epid（裸「第N集」不产身份，属正常）</dt>
          <dd class="font-[var(--jc-fw-semibold)] tabular-nums">{{ num(report.emptyEpidRows) }}</dd>
        </div>
        <div class="min-w-0">
          <dt class="text-muted">集覆盖率（派生行 / 源集数）</dt>
          <dd class="font-[var(--jc-fw-semibold)] tabular-nums">{{ coverageText }}</dd>
        </div>
        <div v-if="fromSrcRows.length" class="min-w-0 sm:col-span-2 lg:col-span-3">
          <dt class="text-muted">身份来源分布</dt>
          <dd class="flex flex-wrap gap-x-[var(--jc-space-4)] gap-y-1">
            <span v-for="s in fromSrcRows" :key="s.name">{{ s.name }} <b class="font-[var(--jc-fw-semibold)]">{{ num(s.n) }}</b></span>
          </dd>
        </div>
      </dl>
      <p v-else class="text-sm text-muted">—</p>
    </ManagePanel>

    <!-- ===== 说明卡：作用 + 四个指标算法 ===== -->
    <ManagePanel title="集名归一是什么（指标怎么算）">
      <div class="flex flex-col gap-[var(--jc-space-2)] text-sm leading-relaxed">
        <p class="text-secondary">
          同一部片在各采集源的集名写法都不一样（「第1集」「EP01」「20260905期」…）。集名归一给每一集算出一个
          <b class="font-[var(--jc-fw-semibold)]">统一身份</b>，播放页切源、继续观看、弹幕都按身份定位集，
          不再依赖各源自己编的集号（换源不会因集号对不上而落错集）。
          它只读源数据、结果可随时清空重建；没有身份时各端自动退回按集名实时解析，不影响播放。
        </p>
        <ul class="flex flex-col gap-1 text-muted list-disc pl-5">
          <li>
            <b class="font-[var(--jc-fw-semibold)] text-secondary">集级对齐率</b>：对齐的集槽 ÷ 全部集槽。
            集槽 =「同一部片的第 N 集位置」；同一槽里各源给出的身份一致（或只有一个源有身份）算对齐，
            不同源给出互相矛盾的身份算未对齐。
          </li>
          <li>
            <b class="font-[var(--jc-fw-semibold)] text-secondary">片级对齐率</b>：全部集槽都对齐的影片 ÷ 有集身份的影片。
          </li>
          <li>
            <b class="font-[var(--jc-fw-semibold)] text-secondary">影片完整度</b>：全部源行都已归一的影片 ÷ 影片总数。
          </li>
          <li>
            <b class="font-[var(--jc-fw-semibold)] text-secondary">源行已归一</b>：已归一的源行 ÷ 源行总数。
            源行 = 一部片在一个采集源的一条播放记录（同一部片多源就有多行）。
          </li>
        </ul>
        <p class="text-muted">
          对齐率读「对齐率快照」（进页面自动拉，可能比实时晚几分钟）；完整度 / 源行数读派生计数快照。
          数据只增不减：清空重建期间数字会先归零再涨回来，属正常。
        </p>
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
        <div class="flex flex-wrap gap-x-6 gap-y-1">
          <span class="text-muted">按状态：</span>
          <span v-for="s in ov.stats.byStatus" :key="s.name" class="mr-3">{{ s.name }}={{ s.n }}</span>
          <span v-if="!ov.stats.byStatus.length" class="text-muted">—</span>
        </div>
        <div class="flex flex-wrap gap-x-6 gap-y-1">
          <span class="text-muted">按来源：</span>
          <span v-for="s in ov.stats.byProvenance" :key="s.name" class="mr-3">{{ s.name }}={{ s.n }}</span>
          <span v-if="!ov.stats.byProvenance.length" class="text-muted">—</span>
        </div>
      </div>
    </ManagePanel>
  </div>
</template>
