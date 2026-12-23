<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import BaseImage from '@/components/base/BaseImage.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import type { TmdbCandidate } from '@/types/manage'

/**
 * 回填横图（openManageDialog 内容组件）。
 *
 * 为什么弹窗（2026-12-19 用户要求）：TMDB 按片名检索常因写法不一致（「第4季」/「第四季」、
 * 副标题、年份错标）搜不到 → FillOne 直接判 miss 且不再重查。这里与「获取豆瓣」同款交互：
 * 默认按影片名搜出 **TMDB 候选条目**列表（带横图小图/年份/类型/简介），点哪条就回填哪条的横图
 * （按 TMDB id 精确取图，不再拿片名重搜）；搜不到可改搜索词/年份重搜，也可「按此词自动回填」取首个命中。
 *
 * confirm 负载：{ tmdbId, tmdbKind, keyword, year } —— tmdbId>0 = 采选定条目；=0 = 按 keyword 自动取首个。
 */
interface Props {
  mid: number
  name: string
  year?: number
  /** 该片当前横图状态提示（待回填 / 已有） */
  hint?: string
}
const props = withDefaults(defineProps<Props>(), { year: 0, hint: '' })

interface BackdropFillChoice {
  tmdbId: number
  tmdbKind: string
  keyword: string
  year: number
}

const emit = defineEmits<{
  (e: 'confirm', payload: BackdropFillChoice): void
}>()

const keyword = ref(props.name)
const yearStr = ref(props.year > 0 ? String(props.year) : '')
const loading = ref(false)
const error = ref('')
const list = ref<TmdbCandidate[]>([])
const searched = ref(false)

function yearOf(): number {
  const y = Number(yearStr.value)
  return Number.isFinite(y) && y > 0 ? Math.floor(y) : 0
}

async function search(): Promise<void> {
  const kw = keyword.value.trim()
  if (!kw) {
    toast('warning', '请填搜索词')
    return
  }
  loading.value = true
  error.value = ''
  try {
    const r = await manageApi.banner.backdropCandidates(props.mid, kw, yearOf())
    list.value = r?.candidates ?? []
    searched.value = true
  } catch (e) {
    error.value = e instanceof Error ? e.message : '搜索失败'
    list.value = []
  } finally {
    loading.value = false
  }
}

function pick(c: TmdbCandidate): void {
  emit('confirm', { tmdbId: c.id, tmdbKind: c.kind, keyword: keyword.value.trim(), year: yearOf() })
}

function autoFill(): void {
  const kw = keyword.value.trim()
  if (!kw) {
    toast('warning', '请填搜索词')
    return
  }
  emit('confirm', { tmdbId: 0, tmdbKind: '', keyword: kw, year: yearOf() })
}

/** 年份与影片年份相近的高亮，提醒别选到翻拍/同名剧 */
function yearHint(c: TmdbCandidate): 'success' | 'warning' | 'default' {
  if (!props.year || !c.year) return 'default'
  const d = Math.abs(c.year - props.year)
  if (d === 0) return 'success'
  if (d <= 1) return 'warning'
  return 'default'
}

onMounted(search)
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <div class="flex flex-col gap-[var(--jc-space-2)]">
      <p class="text-xs text-muted">
        影片 #{{ mid }} · {{ name }}<span v-if="year">（{{ year }}）</span>{{ hint ? ` · ${hint}` : '' }}。
        按 TMDB 搜出候选条目（横图小图/年份/类型），点哪条就回填哪条的横图；搜不到就改搜索词（去掉「第N季」/用别名/换年份）再搜。
      </p>
      <!-- 宽度必须落在包裹 div 上: ManageInput 根就是 <input class="w-full">, 直接在它上面加
           `flex-1` / `w-[92px]` 会与自身 `w-full` 相打（同特异性, 谁赢看 UnoCSS 生成顺序 →
           输入框被挤到 46px 或年份框撑满, 2026-12-19 用户截图报「输入框显示异常」）。 -->
      <div class="flex items-center gap-[var(--jc-space-2)]">
        <div class="min-w-0 flex-1">
          <ManageInput v-model="keyword" placeholder="片名（按 TMDB 检索）" @keydown.enter="search" />
        </div>
        <div class="w-[92px] shrink-0">
          <ManageInput v-model="yearStr" type="number" placeholder="年份" />
        </div>
        <ManageButton variant="outline" :loading="loading" @click="search">搜索</ManageButton>
      </div>
    </div>

    <ManageErrorState v-if="error" title="搜索失败" :description="error" @retry="search" />

    <p v-else-if="loading" class="py-6 text-center text-sm text-secondary">搜索中…</p>

    <p v-else-if="!list.length" class="py-6 text-center text-sm text-secondary">
      {{ searched ? '没有带横图的候选。换个搜索词（去掉副标题/用别名/改用英文名/清空年份）再试。' : '搜索中…' }}
    </p>

    <ul
      v-else
      class="flex max-h-[42vh] flex-col divide-y divide-[var(--jc-border-default)] overflow-auto rounded-[var(--jc-radius-md)] border border-default"
    >
      <li v-for="c in list" :key="`${c.kind}-${c.id}`">
        <button
          type="button"
          class="jc-hotarea flex w-full items-center gap-[var(--jc-space-3)] px-[var(--jc-space-3)] py-[var(--jc-space-2)] text-left hover:bg-[var(--jc-bg-hover)]"
          @click="pick(c)"
        >
          <span class="w-[76px] shrink-0 overflow-hidden rounded-[var(--jc-radius-sm)] bg-elevated">
            <BaseImage :src="c.thumb" :alt="c.title" ratio="16/9" />
          </span>
          <span class="min-w-0 flex-1">
            <span class="block truncate text-sm font-[var(--jc-fw-medium)]">{{ c.title }}</span>
            <span class="mt-1 block truncate text-xs text-muted">
              TMDB {{ c.kind === 'tv' ? '剧集' : '电影' }} #{{ c.id }}{{ c.overview ? ` · ${c.overview}` : '' }}
            </span>
          </span>
          <BaseTag v-if="c.year" :variant="yearHint(c)" size="sm">{{ c.year }}</BaseTag>
          <BaseTag variant="info" size="xs">{{ c.kind === 'tv' ? '剧集' : '电影' }}</BaseTag>
        </button>
      </li>
    </ul>

    <div class="flex flex-wrap items-center justify-end gap-[var(--jc-space-2)] border-t border-subtle pt-[var(--jc-space-3)]">
      <ManageButton variant="ghost" @click="autoFill">按此搜索词自动回填</ManageButton>
    </div>
  </div>
</template>