<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { manageApi } from '@/api'
import { toast } from '@/api/http'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import BaseImage from '@/components/base/BaseImage.vue'
import type { SourceSearchHit } from '@/types/manage'

/**
 * 按源采集 / 重采（openManageDialog 内容组件）。
 *
 * 为什么要弹窗（2026-12-19 用户要求）：按源采集原来直接用影片名去搜 —— 上游站片名写法不一致
 * （库内「现在就出发第4季」、源站多写「第四季」），自动搜经常搜不到。这里像「获取豆瓣」弹窗
 * 一样允许**改搜索词重搜**，候选列出来让人挑；也可以不改词直接「按此关键字自动采集」。
 *
 * confirm 负载：{ vodId, keyword } —— vodId>0 = 采选定那条；vodId=0 = 按 keyword 走智能匹配。
 */
interface Props {
  sourceId: string
  sourceName: string
  /** 默认搜索词（影片名） */
  keyword?: string
  /** 该源已有源行记录的源站 vod id（0=没有/未知）：可直接按 id 精确重采，不用按名搜 */
  sourceVodId?: number
}
const props = withDefaults(defineProps<Props>(), { keyword: '', sourceVodId: 0 })

const emit = defineEmits<{
  (e: 'confirm', payload: { vodId: number; keyword: string }): void
}>()

const kw = ref(props.keyword)
const loading = ref(false)
const error = ref('')
const hits = ref<SourceSearchHit[]>([])
const searched = ref(false)

async function search(): Promise<void> {
  const k = kw.value.trim()
  if (!k) {
    toast('warning', '请填搜索词')
    return
  }
  loading.value = true
  error.value = ''
  try {
    const res = await manageApi.film.searchSources(k, [props.sourceId])
    const first = Array.isArray(res) ? res[0] : undefined
    if (first?.error) {
      error.value = first.error
      hits.value = []
    } else {
      hits.value = first?.hits ?? []
    }
    searched.value = true
  } catch (e) {
    error.value = e instanceof Error ? e.message : '搜索失败'
    hits.value = []
  } finally {
    loading.value = false
  }
}

function meta(h: SourceSearchHit): string {
  return [h.year || '', h.typeName, h.remarks].filter(Boolean).join(' · ') || '—'
}
function pick(h: SourceSearchHit): void {
  emit('confirm', { vodId: h.sourceVodId, keyword: kw.value.trim() })
}
function autoCollect(): void {
  const k = kw.value.trim()
  if (!k) {
    toast('warning', '请填搜索词')
    return
  }
  emit('confirm', { vodId: 0, keyword: k })
}
/** 按该源已记录的 vod id 精确重采（不依赖按名搜索，片名写法不一致也能采到同一部） */
function collectByRecordedId(): void {
  emit('confirm', { vodId: props.sourceVodId, keyword: kw.value.trim() })
}

onMounted(search)
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <div class="flex flex-col gap-[var(--jc-space-2)]">
      <p class="text-xs text-muted">
        采集源：{{ sourceName }}。可改搜索词重搜（源站片名写法可能与库内不同，如「第四季」/「第4季」），
        点候选即采该版本；或直接「按此词自动采集」（精确唯一命中才采，多义会再弹候选）。
      </p>
      <div v-if="sourceVodId > 0" class="flex flex-wrap items-center gap-[var(--jc-space-2)] rounded-[var(--jc-radius-md)] border border-default bg-elevated px-[var(--jc-space-3)] py-[var(--jc-space-2)]">
        <span class="min-w-0 flex-1 text-xs text-secondary">
          该源已记录影片 ID <span class="font-[var(--jc-fw-medium)]">#{{ sourceVodId }}</span>：按记录的 ID 直接重采最稳（不受片名写法影响）；
          若怀疑原记录错片，再用下方的按名搜索重选。
        </span>
        <ManageButton variant="gradient" @click="collectByRecordedId">按记录 ID 重采 #{{ sourceVodId }}</ManageButton>
      </div>
      <div class="flex gap-[var(--jc-space-2)]">
        <ManageInput
          v-model="kw"
          class="flex-1"
          placeholder="搜索词（可加年份/别名）"
          @keydown.enter="search"
        />
        <ManageButton variant="outline" :loading="loading" @click="search">搜索</ManageButton>
      </div>
    </div>

    <ManageErrorState v-if="error" title="搜索失败" :description="error" @retry="search" />

    <p v-else-if="loading" class="py-6 text-center text-sm text-secondary">搜索中…</p>

    <p v-else-if="!hits.length" class="py-6 text-center text-sm text-secondary">
      {{ searched ? '没有候选。换个关键字（去掉副标题/用别名/改用中文序号）再试。' : '搜索中…' }}
    </p>

    <ul
      v-else
      class="flex max-h-[42vh] flex-col gap-[var(--jc-space-2)] overflow-auto rounded-[var(--jc-radius-md)] border border-default p-[var(--jc-space-2)]"
    >
      <li v-for="h in hits" :key="h.sourceVodId">
        <button
          type="button"
          class="jc-hotarea flex w-full items-center gap-[var(--jc-space-3)] rounded-[var(--jc-radius-sm)] px-[var(--jc-space-2)] py-[var(--jc-space-2)] text-left hover:bg-[var(--jc-bg-hover)]"
          data-focusable="true"
          @click="pick(h)"
        >
          <div class="w-[34px] h-[46px] shrink-0 rounded-[var(--jc-radius-sm)] overflow-hidden bg-elevated">
            <BaseImage v-if="h.cover" :src="h.cover" :alt="h.name" ratio="3/4" />
          </div>
          <span class="min-w-0 flex-1">
            <span class="block truncate text-sm font-[var(--jc-fw-medium)]">{{ h.name || `未知影片（#${h.sourceVodId}）` }}</span>
            <span class="mt-1 block text-xs text-muted truncate">{{ meta(h) }} · {{ h.episodes }} 集</span>
          </span>
          <span class="shrink-0 text-xs text-muted">#{{ h.sourceVodId }}</span>
        </button>
      </li>
    </ul>

    <div class="flex flex-wrap items-center justify-end gap-[var(--jc-space-2)] border-t border-subtle pt-[var(--jc-space-3)]">
      <ManageButton variant="ghost" @click="autoCollect">按此搜索词自动采集</ManageButton>
    </div>
  </div>
</template>