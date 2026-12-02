<script setup lang="ts">
/**
 * ManageCard —— 管理端统计卡的唯一口径（对齐仪表盘）。
 *
 * 布局只有一种（横向）：圆形渐变图标 + 「小标签在上 / 大数值在下」，
 * 不再有"值上标签下"那种第二形态（2026-12-02 用户要求统一）。
 *
 *   <ManageCard :value="12" label="运行中任务" icon="clock" tint="from-[#6366f1] to-[#22d3ee]" />
 *   <ManageCard danger :value="3" label="今日失败" icon="alert" tint="...">附加内容</ManageCard>
 */
withDefaults(
  defineProps<{
    value?: string | number
    label?: string
    icon?: string
    /** 图标底色渐变（Tailwind/Uno 的 from-/to- 类） */
    tint?: string
    /** 数值用危险色 */
    danger?: boolean
    as?: string
  }>(),
  { danger: false, as: 'div', tint: 'from-[#6366f1] to-[#22d3ee]' }
)
</script>

<template>
  <component
    :is="as"
    class="bg-surface rounded-card shadow-card px-[var(--jc-space-3)] py-[var(--jc-space-2)] flex items-center gap-[var(--jc-space-2)] min-h-[76px]"
  >
    <div
      v-if="icon"
      class="h-9 w-9 shrink-0 rounded-full flex items-center justify-center text-white bg-gradient-to-br"
      :class="tint"
    >
      <BaseIcon :name="icon" size="18px" />
    </div>
    <div class="flex min-w-0 flex-1 flex-col leading-tight">
      <slot>
        <span class="text-secondary text-xs truncate">{{ label }}</span>
        <span
          class="text-[length:var(--jc-fs-lg)] md:text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-black)] tabular-nums truncate"
          :class="danger ? 'text-[var(--jc-color-danger,#ef4444)]' : ''"
        >{{ value }}</span>
      </slot>
    </div>
  </component>
</template>
