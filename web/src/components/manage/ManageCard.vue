<script setup lang="ts">
import type { Component } from 'vue'
/**
 * ManageCard —— 管理端统计卡的唯一口径（对齐仪表盘）。
 *
 * 布局只有一种（横向）：圆形渐变图标 + 「小标签在上 / 大数值在下」。
 * 图标底色用语义 tone（2026-12-18 令牌统一：原 tint="from-[#xxx] to-[#yyy]" 的
 * Tailwind 色值字符串已废除 —— 颜色只能来自令牌）。
 *
 *   <ManageCard :value="12" label="运行中任务" icon="clock" tone="purple" />
 *   <ManageCard danger :value="3" label="今日失败" icon="alert" tone="danger" />
 */
export type ManageCardTone =
  | 'purple'
  | 'cyan'
  | 'brand'
  | 'success'
  | 'warning'
  | 'danger'
  | 'info'
  | 'neutral'

withDefaults(
  defineProps<{
    value?: string | number
    label?: string
    icon?: string
    /** 图标底色（语义色调，不用颜色字面量） */
    tone?: ManageCardTone
    /** 数值用危险色 */
    danger?: boolean
    /** 数值用链接色（卡片可点击时） */
    link?: boolean
    /** 根元素（'div' | 'article' | RouterLink 等组件对象） */
    as?: string | Component
  }>(),
  { danger: false, link: false, as: 'div', tone: 'purple' }
)
</script>

<template>
  <component
    :is="as"
    class="bg-surface rounded-card shadow-card px-[var(--jc-space-3)] py-[var(--jc-space-2)] flex items-center gap-[var(--jc-space-2)] min-h-[76px]"
  >
    <div
      v-if="icon"
      class="jc-mcard__tint h-9 w-9 shrink-0 rounded-full flex items-center justify-center text-[var(--jc-on-accent)]"
      :class="`jc-mcard__tint--${tone}`"
    >
      <BaseIcon :name="icon" size="18px" />
    </div>
    <div class="flex min-w-0 flex-1 flex-col leading-tight">
      <slot>
        <span class="text-secondary text-xs truncate">{{ label }}</span>
        <span
          class="text-[length:var(--jc-fs-lg)] md:text-[length:var(--jc-fs-xl)] font-[var(--jc-fw-black)] tabular-nums truncate"
          :class="danger ? 'text-[var(--jc-danger)]' : (link ? 'text-link' : '')"
        >{{ value }}</span>
      </slot>
    </div>
  </component>
</template>

<style scoped>
.jc-mcard__tint {
  background-image: var(--jc-brand-gradient);
}
.jc-mcard__tint--purple { background-image: var(--jc-brand-gradient); }
.jc-mcard__tint--cyan {
  background-image: linear-gradient(135deg, var(--jc-brand-cyan), var(--jc-info));
}
.jc-mcard__tint--brand {
  background-image: linear-gradient(135deg, var(--jc-brand-primary), var(--jc-warning));
}
.jc-mcard__tint--success {
  background-image: linear-gradient(135deg, var(--jc-success), var(--jc-brand-cyan));
}
.jc-mcard__tint--warning {
  background-image: linear-gradient(135deg, var(--jc-warning), var(--jc-warning-soft));
}
.jc-mcard__tint--danger {
  background-image: linear-gradient(135deg, var(--jc-danger), var(--jc-warning));
}
.jc-mcard__tint--info {
  background-image: linear-gradient(135deg, var(--jc-info), var(--jc-success));
}
.jc-mcard__tint--neutral {
  background-image: linear-gradient(135deg, var(--jc-text-muted), var(--jc-text-disabled));
}
</style>
