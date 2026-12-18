<script setup lang="ts">
/**
 * ManagePageHeader —— 管理端「页面级」标题（设计稿 .page-head，2026-12-18 后台统一口径）
 *
 * 列表页 / 设置页 / 仪表盘唯一页面标题：左侧标题 + 可选副信息，右侧 #actions 承载主操作。
 * 约束：
 *  - 表格页的标题不再放进 ManageTable 的 #toolbar（那是表格自己的工具条），统一挪到这里；
 *  - 卡片/分区标题（.panel__t）不用本件 —— 用 ManagePanel 的 title。
 */
defineProps<{
  title: string
  /** 副信息（计数 / 说明 / 时间）；需要带样式的文本时用 #sub 插槽 */
  sub?: string
}>()
</script>

<template>
  <header class="jc-page-head flex shrink-0 flex-wrap items-end justify-between gap-[var(--jc-space-3)]">
    <div class="min-w-0">
      <h1 class="jc-page-head__title text-primary">{{ title }}</h1>
      <p v-if="sub || $slots.sub" class="jc-page-head__sub text-muted">
        <slot name="sub">{{ sub }}</slot>
      </p>
    </div>
    <div v-if="$slots.actions" class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
      <slot name="actions" />
    </div>
  </header>
</template>

<style scoped>
.jc-page-head__title {
  font-size: var(--jc-fs-lg);
  font-weight: var(--jc-fw-bold);
  letter-spacing: -0.015em;
  line-height: 1.25;
}
.jc-page-head__sub {
  margin-top: var(--jc-space-1);
  font-size: var(--jc-fs-caption);
  line-height: 1.4;
}
</style>