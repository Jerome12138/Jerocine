<script setup lang="ts">
/**
 * ManageCard —— 管理端统一卡片容器。
 *
 * 口径对齐仪表盘统计卡（同 padding / 同圆角 / 同阴影 / 同最小高度），
 * 解决各页面自写卡片导致的"移动端特别臃肿"：仪表盘是 min-h-[76px] + px-3 py-2，
 * 而任务中心此前用 p-3/p-4 + flex-col gap-2，手机上一条记录占掉半屏。
 *
 * 用法：
 *   <ManageCard>单行内容</ManageCard>
 *   <ManageCard stacked>多行内容（纵向排列）</ManageCard>
 */
withDefaults(
  defineProps<{
    /** 纵向排列（默认单行居中对齐，与仪表盘一致） */
    stacked?: boolean
    /** 语义标签，列表项用 article，统计块用 div */
    as?: string
  }>(),
  { stacked: false, as: 'div' }
)
</script>

<template>
  <component
    :is="as"
    class="bg-surface rounded-card shadow-card px-[var(--jc-space-3)] py-[var(--jc-space-2)] min-h-[76px]"
    :class="stacked ? 'flex flex-col justify-center gap-[var(--jc-space-1)]' : 'flex items-center gap-[var(--jc-space-2)]'"
  >
    <slot />
  </component>
</template>
