<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import { collectAmountLabel, deleteSourceRow, normalizeCollectResult } from '@/api/manage/film'
import type {
  CollectSource,
  ManageFilmDetailResp,
  ManageFilmSource,
  ManageSourceRow,
  SourceFilmResult,
  SourceSearchHit
} from '@/types/manage'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import BaseImage from '@/components/base/BaseImage.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import SourceCandidateDialog from '@/components/manage/SourceCandidateDialog.vue'
import { useAsyncAction } from '@/composables/useAsyncAction'
import { openManageDialog } from '@/composables/useManageDialog'
import { confirm } from '@/composables/useConfirm'
import DoubanMatchDialog from './DoubanMatchDialog.vue'
import SourceCollectDialog from './SourceCollectDialog.vue'

const route = useRoute()
const router = useRouter()
const data = ref<ManageFilmDetailResp | null>(null)
/** 全部采集源(用于合并展示未采集源) */
const collectSources = ref<CollectSource[]>([])
const loading = ref(true)
const error = ref('')

/** 当前影片 mid(来自 query.id) */
const mid = computed(() => String(route.query.id ?? '').trim())

/** 正在采集的源(按 siteId, 用于按钮 loading) */
const collecting = ref<Record<string, boolean>>({})

/** 候选选择对话框状态(同名多版本) */
const candidateDialog = ref<{
  visible: boolean
  sourceId: string
  sourceName: string
  list: SourceSearchHit[]
}>({ visible: false, sourceId: '', sourceName: '', list: [] })
/** 候选弹框内正在采集(锁定交互) */
const candidatePicking = ref(false)

const movie = computed(() => data.value?.movie ?? null)

/** TMDB 外链（kind 缺省按 movie，tv 走 /tv/） */
const tmdbUrl = computed(() => {
  const m = movie.value
  if (!m?.tmdbId) return ''
  return `https://www.themoviedb.org/${m.tmdbKind === 'tv' ? 'tv' : 'movie'}/${m.tmdbId}`
})

/** 简介纯文本：上游 content 是 HTML（如 `<p>…</p>`），直接插值会把标签原样显示在页面上。
 *  与公开详情页 cleanContent 同口径（去标签 + 去实体）。 */
const contentText = computed(() => {
  const raw = movie.value?.content ?? ''
  if (!raw) return ''
  return raw
    .replace(/<[^>]*>/g, '')
    .replace(/&nbsp;/g, ' ')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&')
    .trim()
})
const sources = computed(() => data.value?.sources ?? [])
/** 影片是否在回收站(软删): 公开读路径把已删影片当不存在, 跳转按钮需禁用并提示 */
const isDeletedMovie = computed(() => (movie.value?.deletedAt ?? 0) > 0)

/**
 * 合并行: 以「全部采集源 ∪ 详情中出现的源」为全集, 按 siteId 聚合。
 * - episodes: 该 siteId 在详情里所有 playFrom 的集数总和(0 = 未采集);
 * - master / siteName: 优先取采集源元信息, 缺失再回退详情/siteId;
 * - collected: episodes > 0;
 * - disabled: 源已停用(服务端仍允许单源手动采, 但要标出来避免误判可用状态)。
 */
interface DupGroup {
  playFrom: string
  rows: ManageSourceRow[]
}

interface MergedSource {
  siteId: string
  siteName: string
  master: boolean
  episodes: number
  collected: boolean
  disabled: boolean
  /** 该源采纳行记录的源站 vod id（0=未知）：重采弹窗可直接按 id 精确采 */
  sourceVodId: number
  /** 该站下存在多行源的组（按 playFrom 分组；空 = 无重复，正常态） */
  dupGroups: DupGroup[]
}

const mergedSources = computed<MergedSource[]>(() => {
  // 1) 按 siteId 聚合详情里各源的集数；同时收集「多行组」（同一 playFrom 有多条源行）
  const detailBySite = new Map<
    string,
    { name: string; master: boolean; episodes: number; sourceVodId: number; dupGroups: DupGroup[] }
  >()
  for (const s of sources.value) {
    const prev = detailBySite.get(s.siteId)
    const eps = (prev?.episodes ?? 0) + s.episodes.length
    const dupGroups = prev?.dupGroups ?? []
    if (s.rows && s.rows.length > 1) {
      dupGroups.push({ playFrom: s.playFrom, rows: s.rows })
    }
    // 采纳行的 sourceVodId（rows 只在多行组下发，单行走服务端下发的 sourceVodId）
    const chosenVodId =
      s.rows?.find((r) => r.chosen)?.sourceVodId ?? s.sourceVodId ?? 0
    detailBySite.set(s.siteId, {
      name: prev?.name || s.siteName,
      master: prev?.master || s.master,
      episodes: eps,
      sourceVodId: prev?.sourceVodId || chosenVodId || 0,
      dupGroups
    })
  }

  const rows: MergedSource[] = []
  const used = new Set<string>()

  // 2) 以全部采集源为基准(保持采集源列表顺序)
  for (const c of collectSources.value) {
    used.add(c.id)
    const d = detailBySite.get(c.id)
    rows.push({
      siteId: c.id,
      siteName: c.name || d?.name || c.id,
      master: c.grade === 0,
      episodes: d?.episodes ?? 0,
      collected: (d?.episodes ?? 0) > 0,
      disabled: !c.state,
      sourceVodId: d?.sourceVodId ?? 0,
      dupGroups: d?.dupGroups ?? []
    })
  }

  // 3) 详情里有、但采集源列表已无(被删除的源)的库存数据也补上
  for (const [siteId, d] of detailBySite) {
    if (used.has(siteId)) continue
    rows.push({
      siteId,
      siteName: d.name || siteId,
      master: d.master,
      episodes: d.episodes,
      collected: d.episodes > 0,
      disabled: false,
      sourceVodId: d.sourceVodId,
      dupGroups: d.dupGroups
    })
  }

  return rows
})

/**
 * 「重复源行」展开状态（按 siteId）。
 *
 * 这里的内容是**排障视图**，不是常规操作：同一 (站点, 线路) 有多条源行属异常态
 * （上游改片名留下历史键行），平时不占版面、有才显示。
 */
const expandedDup = ref<Record<string, boolean>>({})
const deletingRow = ref<number | null>(null)

/** 该站下重复行的总条数（含被采纳那条） */
function totalDupRows(row: MergedSource): number {
  return row.dupGroups.reduce((n, g) => n + g.rows.length, 0)
}

function fmtTs(ms: number): string {
  if (!ms) return '—'
  const d = new Date(ms)
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/**
 * 删一条重复源行 —— **组内任意一条都能删**，包括「当前生效」那条。
 *
 * 为什么不禁着删采纳行：择优是算法判断（本片键 > dup_copy > 集数 > 时间），
 * 不代表内容正确。实测有「上游同一 vodId 换片」（文武 → 文武2026）的情况，
 * 被选中的那条未必是运营想要的。删掉后同组剩下那条自动接管。
 *
 * 服务端只守一条边界：不能删空组（该源只有这一条时拒绝）。
 * 前端把「删的是当前生效行」这个后果在确认框里点明，避免误删后内容降级不知情。
 */
async function removeSourceRow(group: DupGroup, r: ManageSourceRow): Promise<void> {
  const rest = group.rows.filter((x) => x.rowId !== r.rowId)
  // 剩下那条会接管；只有一条可提示它的集数，多条则只说条数
  const restDesc =
    rest.length === 1
      ? `剩下的 1 条（${rest[0]!.episodeCount} 集）将接管该源`
      : `剩下的 ${rest.length} 条会重新择优`
  const ok = await confirm({
    title: r.chosen ? '删除「当前生效」这条源行？' : '删除这条重复源行？',
    desc: r.chosen
      ? `${group.playFrom} · ${r.episodeCount} 集 · 匹配键 ${r.matchKey}
` +
        `**这条是当前前台正在用的**，删除后${restDesc} —— 若它集数更少，前台可播集数会变少。
` +
        '该行连同它的集身份派生行一并删除。'
      : `${group.playFrom} · ${r.episodeCount} 集 · 匹配键 ${r.matchKey}
` +
        '该行连同它的集身份派生行一并删除；当前生效的是同组另一条，前台不受影响。',
    okText: '删除',
    danger: true
  })
  if (!ok) return
  deletingRow.value = r.rowId
  try {
    await deleteSourceRow(mid.value, r.rowId)
    toast('success', '已删除该重复源行')
    await load()
  } finally {
    deletingRow.value = null
  }
}

async function load(): Promise<void> {
  if (!mid.value) {
    error.value = '缺少影片 ID'
    loading.value = false
    return
  }
  loading.value = true
  error.value = ''
  try {
    data.value = await manageApi.film.detail(mid.value)
  } catch (e: unknown) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

/** 采集写操作统一 useAsyncAction: busy 并发拦截(重操作全局串行), 异常 toast 由 run
 *  单点; silent=true 关拦截器通用「操作成功」—— 单源采集业务失败时 HTTP 仍是 200,
 *  结果内 error 字段才代表真实成败, 由 handleCollectResult 自管提示。 */
const { busy, run } = useAsyncAction()

/** 获取豆瓣 ID/评分：先弹窗（可改片名、可挑候选），再按选择写入 */
const doubanBusy = ref(false)
async function refreshDouban(): Promise<void> {
  const cur = movie.value
  const id = cur?.mid ?? Number(mid.value)
  if (!id) return
  const picked = await openManageDialog<{ dbId: number }>({
    title: '获取豆瓣 ID / 评分',
    component: DoubanMatchDialog,
    props: { mid: id, name: cur?.name ?? '', year: cur?.year ?? 0 },
    width: '620px'
  })
  if (!picked) return
  doubanBusy.value = true
  try {
    const r = await manageApi.film.refreshDouban(id, picked.dbId)
    const score = r.dbScore > 0 ? r.dbScore.toFixed(1) : '暂无评分'
    toast('success', `豆瓣：${r.title}（${r.year || '—'}）· ID ${r.dbId} · ${score}${r.votes ? `（${r.votes} 人）` : ''}`)
    if (r.warning) toast('warning', r.warning)
    await load()
  } catch (e) {
    toast('error', e instanceof Error ? e.message : '获取失败')
  } finally {
    doubanBusy.value = false
  }
}

/** 采集/重采单源（2026-12-19 起先弹窗可改搜索词）：
 *  弹窗 = 与「获取豆瓣」同款：默认影片名可改，搜候选点一个（vodId 精确采），或「按此搜索词自动采集」。 */
async function openCollect(row: MergedSource): Promise<void> {
  if (!mid.value) return
  const choice = await openManageDialog<{ vodId: number; keyword: string }>({
    title: row.collected ? `重采 · ${row.siteName}` : `采集 · ${row.siteName}`,
    component: SourceCollectDialog,
    props: {
      sourceId: row.siteId,
      sourceName: row.siteName,
      keyword: movie.value?.name ?? '',
      sourceVodId: row.sourceVodId
    },
    width: '620px'
  })
  if (!choice) return
  await collectOne(row, choice)
}

/** 采集单源: collectFilm({ sourceId, vodId | keyword+mid }) → 处理 collected / candidates */
async function collectOne(
  row: MergedSource,
  choice: { vodId: number; keyword: string }
): Promise<void> {
  if (!mid.value) return
  collecting.value[row.siteId] = true
  await run({
    action: async () => {
      const payload =
        choice.vodId > 0
          ? { sourceId: row.siteId, vodId: choice.vodId }
          : { sourceId: row.siteId, mid: Number(mid.value), keyword: choice.keyword }
      const res = await manageApi.film.collectFilm(payload, { silent: true })
      const hit = pickResult(res, row.siteId)
      await handleCollectResult(hit, row.siteName, row.siteId)
    }
  })
  collecting.value[row.siteId] = false
}

/** 从(单个/数组)结果里取对应源结果 */
function pickResult(
  res: SourceFilmResult | SourceFilmResult[],
  siteId: string
): SourceFilmResult | undefined {
  const list = normalizeCollectResult(res)
  return list.find((r) => r.sourceId === siteId) ?? list[0]
}

/** 统一处理一条源采集结果: 成功重载 / 候选弹框 / 未搜到提示 */
async function handleCollectResult(
  hit: SourceFilmResult | undefined,
  sourceName: string,
  sourceId: string
): Promise<void> {
  if (!hit) {
    toast('error', `${sourceName} 未返回结果`)
    return
  }
  if (hit.error) {
    toast('error', `${sourceName} 采集失败: ${hit.error}`)
    return
  }
  if (hit.collected > 0) {
    toast('success', `${sourceName} 采集完成, 入库 ${collectAmountLabel(hit)}`)
    await load()
    return
  }
  if (hit.candidates && hit.candidates.length) {
    candidateDialog.value = {
      visible: true,
      sourceId,
      sourceName,
      list: hit.candidates
    }
    return
  }
  toast('error', `${sourceName} 未搜到此片`)
}

/** 候选弹框选定某版本: collectFilm({ sourceId, vodId }) → 成功重载(异常 toast 由 run 单点) */
async function onPickCandidate(h: SourceSearchHit): Promise<void> {
  const { sourceId, sourceName } = candidateDialog.value
  if (!sourceId) return
  candidatePicking.value = true
  collecting.value[sourceId] = true
  await run({
    action: async () => {
      const res = await manageApi.film.collectFilm(
        { sourceId, vodId: h.sourceVodId },
        { silent: true }
      )
      const hit = pickResult(res, sourceId)
      if (hit && !hit.error && hit.collected > 0) {
        toast('success', `${sourceName} 采集完成, 入库 ${collectAmountLabel(hit)}`)
        candidateDialog.value.visible = false
        await load()
      } else if (hit?.error) {
        toast('error', `${sourceName} 采集失败: ${hit.error}`)
      } else {
        toast('error', `${sourceName} 采集未入库`)
      }
    }
  })
  candidatePicking.value = false
  collecting.value[sourceId] = false
}

/** 去公开详情页(公开路由约定 query.link 承载 mid)。已软删影片公开页视为不存在, 不跳 */
function gotoDetail(): void {
  if (!mid.value || isDeletedMovie.value) return
  router.push({ path: '/filmDetail', query: { link: mid.value } })
}

/** 去公开播放页: source 用 `siteId:playFrom` 形式(与后端 PlaySource.id 对齐)。已软删不跳 */
function gotoPlay(): void {
  if (!mid.value || isDeletedMovie.value) return
  const first = sources.value[0]
  const query: Record<string, string> = { id: mid.value, episode: '0' }
  if (first) query.source = `${first.siteId}:${first.playFrom}`
  router.push({ path: '/play', query })
}

/** 采集源列表(独立于详情加载, 失败不阻断详情, 但要显式提示——否则"按源补采"悄悄不可用) */
const sourceListError = ref('')
async function loadSources(): Promise<void> {
  sourceListError.value = ''
  try {
    collectSources.value = await manageApi.collect.list()
  } catch (e) {
    sourceListError.value = (e as Error).message ?? '加载失败'
  }
}

onMounted(async () => {
  await load()
  await loadSources()
})
</script>

<template>
  <ManagePanel>
      <template #actions>
        <ManageButton
          variant="outline"
          :disabled="!movie || isDeletedMovie"
          :title="isDeletedMovie ? '影片在回收站，公开页不可见；请先在影片列表「回收站」页签恢复' : ''"
          @click="gotoDetail"
        >
          <BaseIcon name="film" size="16px" /> 去详情页
        </ManageButton>
        <ManageButton
          variant="gradient"
          :disabled="!sources.length || isDeletedMovie"
          :title="isDeletedMovie ? '影片在回收站，公开页不可见；请先在影片列表「回收站」页签恢复' : ''"
          @click="gotoPlay"
        >
          <BaseIcon name="play" size="16px" /> 去播放页
        </ManageButton>
        <ManageButton
          variant="outline"
          :loading="doubanBusy"
          :disabled="!movie || isDeletedMovie"
          title="按片名去豆瓣匹配，写回 db_id 与评分（movie + movie_search）"
          @click="refreshDouban"
        >
          <BaseIcon name="heart" size="16px" /> 获取豆瓣
        </ManageButton>
        <ManageButton variant="ghost" @click="router.back()">返回</ManageButton>
      </template>

    <div v-if="loading" class="flex flex-col gap-[var(--jc-space-3)]">
      <BaseSkeleton shape="rect" height="240px" />
      <BaseSkeleton v-for="i in 4" :key="i" shape="rect" height="20px" />
    </div>

    <BaseEmpty v-else-if="error || !movie" :description="error || '未找到影片'" />

    <template v-else>
      <!-- ===== 影片信息 ===== -->
      <article class="flex flex-col md:flex-row gap-[var(--jc-space-6)]">
        <div class="w-full md:w-[200px] shrink-0 rounded-[var(--jc-radius-lg)] overflow-hidden">
          <BaseImage :src="movie.cover" :alt="movie.name" ratio="3/4" />
        </div>
        <div class="flex-1 flex flex-col gap-[var(--jc-space-3)] min-w-0">
          <h3 class="text-[length:var(--jc-fs-2xl)] font-[var(--jc-fw-bold)]">
            {{ movie.name }}
            <span v-if="movie.subTitle" class="text-base text-muted font-normal ml-2">
              {{ movie.subTitle }}
            </span>
          </h3>
          <!-- 评分 / 豆瓣 ID / TMDB ID（带外链；豆瓣链接只在 dbId>0 时；TMDB 取横图回填记下的 tmdb_id/tmdb_kind） -->
          <div class="flex flex-wrap items-center gap-x-[var(--jc-space-4)] gap-y-[var(--jc-space-1)] text-sm text-secondary">
            <span>
              <span class="text-muted">评分：</span>
              <span
                class="tabular-nums font-[var(--jc-fw-semibold)]"
                :class="movie.dbScore ? 'text-[var(--jc-warning)]' : 'text-muted'"
              >{{ movie.dbScore ? movie.dbScore.toFixed(1) : '—' }}</span>
            </span>
            <span>
              <span class="text-muted">豆瓣 ID：</span>
              <a
                v-if="movie.dbId"
                :href="`https://movie.douban.com/subject/${movie.dbId}/`"
                target="_blank"
                rel="noopener noreferrer"
                class="text-link hover:underline tabular-nums"
              >{{ movie.dbId }}</a>
              <span v-else class="text-muted">—</span>
            </span>
            <span>
              <span class="text-muted">TMDB ID：</span>
              <a
                v-if="movie.tmdbId"
                :href="tmdbUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="text-link hover:underline tabular-nums"
              >{{ movie.tmdbId }}</a>
              <span v-else class="text-muted">—</span>
            </span>
          </div>
          <div class="flex flex-wrap gap-[var(--jc-space-2)]">
            <BaseTag v-if="isDeletedMovie" variant="danger">回收站</BaseTag>
            <BaseTag v-if="movie.cName" variant="purple">{{ movie.cName }}</BaseTag>
            <BaseTag v-if="movie.year">{{ movie.year }}</BaseTag>
            <BaseTag v-if="movie.area">{{ movie.area }}</BaseTag>
            <BaseTag v-if="movie.remarks" variant="info">{{ movie.remarks }}</BaseTag>
          </div>
          <p class="text-sm text-secondary">
            <span class="text-muted">导演：</span>{{ movie.director || '—' }}
          </p>
          <p class="text-sm text-secondary">
            <span class="text-muted">主演：</span>{{ movie.actor || '—' }}
          </p>
          <p class="text-sm text-secondary">
            <span class="text-muted">语言：</span>{{ movie.language || '—' }}
          </p>
          <p class="text-sm text-muted whitespace-pre-line max-h-[240px] overflow-auto">
            {{ contentText || '暂无简介' }}
          </p>
        </div>
      </article>

      <!-- ===== 采集源(合并: 已采集显集数 + 未采集源) ===== -->
      <section class="mt-[var(--jc-space-6)]">
        <div class="flex items-center justify-between mb-[var(--jc-space-3)]">
          <h4 class="text-base font-[var(--jc-fw-semibold)]">
            采集源 <span class="text-muted text-sm">({{ mergedSources.length }})</span>
          </h4>
        </div>

        <!-- 源列表加载失败: 显式提示(否则"未采集"行整体消失, 按源补采能力悄悄不可用) -->
        <div
          v-if="sourceListError"
          class="flex items-center gap-[var(--jc-space-2)] mb-[var(--jc-space-3)] text-sm text-[var(--jc-warning)] flex-wrap"
        >
          <BaseIcon name="info" size="14px" />
          <span>采集源列表加载失败，仅显示已采集源：{{ sourceListError }}</span>
          <ManageButton variant="ghost" @click="loadSources">重试</ManageButton>
        </div>

        <BaseEmpty v-if="!mergedSources.length" description="暂无采集源" />

        <!-- 宽屏自适应 2 列（源多时 24 行一列太长，2026-12-19 用户要求）；窄屏仍 1 列 -->
        <div v-else class="grid grid-cols-1 gap-[var(--jc-space-2)] xl:grid-cols-2">
          <div v-for="row in mergedSources" :key="row.siteId" class="flex flex-col min-w-0">
            <div
              class="flex items-center gap-[var(--jc-space-3)] p-[var(--jc-space-3)] flex-wrap border border-default rounded-[var(--jc-radius-md)] bg-elevated"
            >
              <span class="font-[var(--jc-fw-medium)] text-primary">{{ row.siteName }}</span>
              <BaseTag v-if="row.master" variant="brand" size="xs">主站</BaseTag>
              <BaseTag v-if="row.disabled" variant="warning" size="xs">已停用</BaseTag>
              <BaseTag v-if="row.collected" variant="success" size="xs">{{ row.episodes }} 集</BaseTag>
              <BaseTag v-else variant="default" size="xs">未采集</BaseTag>
              <!-- 同一 (站点, 线路) 有多条源行: 平时隐藏, 只给一个角标 -->
              <BaseTag v-if="row.dupGroups.length" variant="warning" size="xs">
                重复源行 {{ totalDupRows(row) }}
              </BaseTag>
              <div class="flex-1" />
              <ManageButton
                v-if="row.dupGroups.length"
                variant="ghost"
                size="sm"
                @click="expandedDup[row.siteId] = !expandedDup[row.siteId]"
              >
                <BaseIcon name="info" size="14px" />
                {{ expandedDup[row.siteId] ? '收起明细' : '查看明细' }}
              </ManageButton>
              <ManageButton
                :variant="row.collected ? 'outline' : 'primary'"
                size="sm"
                :loading="collecting[row.siteId]"
                :disabled="busy"
                :title="row.disabled ? '该源已停用，仅此处可手动采集' : ''"
                @click="openCollect(row)"
              >
                <BaseIcon name="magic" size="16px" /> {{ row.collected ? '重采' : '采集' }}
              </ManageButton>
            </div>

            <div
              v-if="row.dupGroups.length && expandedDup[row.siteId]"
              class="mt-[var(--jc-space-2)] flex flex-col gap-[var(--jc-space-2)]"
            >
              <div
                v-for="g in row.dupGroups"
                :key="g.playFrom"
                class="p-[var(--jc-space-3)] border border-dashed border-[var(--jc-warning)] rounded-[var(--jc-radius-md)]"
              >
                <div class="text-xs text-muted mb-[var(--jc-space-2)]">
                  线路 <span class="text-secondary">{{ g.playFrom }}</span> ·
                  {{ g.rows.length }} 条源行（上游改名会留下历史键行；前台只采用「当前」那条）
                </div>
                <div class="flex flex-col gap-[var(--jc-space-1)]">
                  <div
                    v-for="r in g.rows"
                    :key="r.rowId"
                    class="flex items-center gap-[var(--jc-space-2)] flex-wrap text-sm py-1"
                  >
                    <BaseTag v-if="r.chosen" variant="success" size="xs">当前生效</BaseTag>
                    <BaseTag v-else variant="default" size="xs">未采纳</BaseTag>
                    <span class="text-secondary">{{ r.episodeCount }} 集</span>
                    <span class="text-muted text-xs">dup_copy={{ r.dupCopy }}</span>
                    <span class="text-muted text-xs">更新 {{ fmtTs(r.updatedAt) }}</span>
                    <span class="text-muted text-xs font-mono">key={{ r.matchKey }}</span>
                    <div class="flex-1" />
                    <ManageButton
                      variant="ghost"
                      size="sm"
                      :loading="deletingRow === r.rowId"
                      :disabled="deletingRow !== null"
                      @click="removeSourceRow(g, r)"
                    >
                      删除
                    </ManageButton>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>
    </template>

    <!-- 同名多版本选择对话框(详情页与新增页共用组件) -->
    <SourceCandidateDialog
      v-model:visible="candidateDialog.visible"
      :candidates="candidateDialog.list"
      :source-name="candidateDialog.sourceName"
      :picking="candidatePicking"
      @pick="onPickCandidate"
    />
  </ManagePanel>
</template>
