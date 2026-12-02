<script setup lang="ts">
/**
 * ManageCard —— 管理端统计卡/内容卡的统一口径。
 *
 * 基准：仪表盘统计卡（bg-surface + rounded-card + shadow-card + px-3 py-2 + min-h-[76px]）。
 * 三种用法：
 *   1) 纯容器：<ManageCard>任意内容</ManageCard>
 *   2) 数值卡（值在上）：<ManageCard stacked :value="n" label="今日成功" />
 *   3) 数值卡（值在下，遥测用）：<ManageCard stacked label-first :value="n" label="PV" />
 * danger 用于"需要注意"的数值（如错误数、今日失败）。
 */
withDefaults(
  defineProps<{
    value?: string | number
    label?: string
    stacked?: boolean
    labelFirst?: boolean
    danger?: boolean
    as?: string
  }>(),
  { stacked: false, labelFirst: false, danger: false, as: 'div' }
)
</script>

<template>
  <component
    :is="as"
    class="bg-surface rounded-card shadow-card px-[var(--jc-space-3)] py-[var(--jc-space-2)] min-h-[76px]"
    :class="stacked ? 'flex flex-col justify-center gap-[var(--jc-space-1)]' : 'flex items-center gap-[var(--jc-space-2)]'"
  >
    <template v-if="label !== undefined">
      <span v-if="labelFirst" class="text-xs text-muted">{{ label }}</span>
      <span
        class="text-[28px] font-[var(--jc-fw-semibold)] leading-tight"
        :class="danger ? 'text-[var(--jc-color-danger,#ef4444)]' : ''"
      >{{ value }}</span>
      <span v-if="!labelFirst" class="text-xs text-muted">{{ label }}</span>
    </template>
    <slot v-else />
  </component>
</template>
