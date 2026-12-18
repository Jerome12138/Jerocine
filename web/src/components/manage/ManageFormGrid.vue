<script setup lang="ts">
/**
 * ManageFormGrid —— 管理端表单两列栅格（设计稿 .form-grid，2026-12-18）
 *
 * ≥768px 两列（minmax(0,1fr)，子项不撑破列）；窄屏自动落一列。
 * 用于设置页 / 表单页 / 弹窗里成对的字段 —— 取代每页手写
 * `grid grid-cols-1 md:grid-cols-2 gap-[var(--jc-space-4)]`。
 */
withDefaults(defineProps<{ cols?: 2 | 3 }>(), { cols: 2 })
</script>

<template>
  <div
    class="jc-form-grid grid grid-cols-1 gap-x-[var(--jc-space-5)] gap-y-[var(--jc-space-4)]"
    :class="cols === 3 ? 'lg:grid-cols-3 md:grid-cols-2' : 'md:grid-cols-2'"
  >
    <slot />
  </div>
</template>