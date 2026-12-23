<script setup lang="ts">
import { ref } from 'vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageInput from '@/components/manage/ManageInput.vue'

/**
 * 回填横图（openManageDialog 内容组件）。
 *
 * 为什么弹窗（2026-12-19 用户要求）：TMDB 按片名检索常因写法不一致（「第4季」/「第四季」、
 * 副标题、年份错标）搜不到 → FillOne 直接判 miss 且不再重查。这里像「获取豆瓣」一样允许改
 * 搜索词/年份重查（给 keyword 时后端会无视「已有 / 已判 miss」直接按这个词查）。
 *
 * confirm 负载：{ keyword, year } —— keyword 空串 = 走原逻辑（已有则 already / 检索无果 miss）。
 */
interface Props {
  mid: number
  name: string
  year?: number
  /** 该片当前横图状态提示（待回填 / 已有） */
  hint?: string
}
const props = withDefaults(defineProps<Props>(), { year: 0, hint: '' })

const emit = defineEmits<{
  (e: 'confirm', payload: { keyword: string; year: number }): void
}>()

const keyword = ref(props.name)
const yearStr = ref(props.year > 0 ? String(props.year) : '')

function confirm(): void {
  const y = Number(yearStr.value)
  emit('confirm', { keyword: keyword.value.trim(), year: Number.isFinite(y) && y > 0 ? Math.floor(y) : 0 })
}
</script>

<template>
  <div class="flex flex-col gap-[var(--jc-space-4)]">
    <p class="text-xs text-muted">
      影片 #{{ mid }} · {{ name }}<span v-if="year">（{{ year }}）</span>{{ hint ? ` · ${hint}` : '' }}。
      按 TMDB 检索并下载横图；搜不到就改搜索词（去掉「第N季」/用别名/换年份）再试。
    </p>
    <div class="flex flex-col gap-[var(--jc-space-2)]">
      <label class="flex flex-col gap-[var(--jc-space-1)]">
        <span class="text-sm text-secondary">搜索词</span>
        <ManageInput v-model="keyword" placeholder="片名（按 TMDB 检索）" @keydown.enter="confirm" />
      </label>
      <label class="flex flex-col gap-[var(--jc-space-1)]">
        <span class="text-sm text-secondary">年份（可留空）</span>
        <ManageInput v-model="yearStr" type="number" placeholder="如 2026" />
      </label>
    </div>
    <div class="flex items-center justify-end gap-[var(--jc-space-2)] border-t border-subtle pt-[var(--jc-space-3)]">
      <ManageButton variant="gradient" @click="confirm">按此搜索词回填</ManageButton>
    </div>
  </div>
</template>