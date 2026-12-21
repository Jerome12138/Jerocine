<script setup lang="ts">
/**
 * ManagePageHeader —— 管理端「页面头行」（2026-12-18 后台统一口径；同日去重）
 *
 * 页面标题已由顶部导航栏 ManageHeader（.jc-mheader__title，h1）唯一承载 ——
 * 这里**不再渲染 h1**（避免「顶栏 影片管理 + 页内 影片管理」上下重复）；
 * 只承载页面级副信息（sub / #sub）与页面级操作（#actions）。
 * 两者都没有时不渲染（不占高度）。
 *
 * 约束：
 *  - 表格页的标题/工具条不进 ManageTable 的 #toolbar（那是表格自己的工具条）；
 *  - 分区卡标题（.panel__t）不用本件 —— 用 ManagePanel 的 title；单卡整页的页面标题已并入顶栏，卡上不再重复写 title。
 */
defineProps<{
  /** 副信息（计数 / 说明 / 时间）；需要带样式的文本时用 #sub 插槽 */
  sub?: string
}>()
</script>

<template>
  <header
    v-if="sub || $slots.sub || $slots.actions"
    class="jc-page-head flex shrink-0 flex-wrap items-center justify-between gap-[var(--jc-space-3)]"
  >
    <p v-if="sub || $slots.sub" class="jc-page-head__sub text-muted min-w-0">
      <slot name="sub">{{ sub }}</slot>
    </p>
    <div v-if="$slots.actions" class="jc-page-head__actions flex flex-wrap items-center gap-[var(--jc-space-2)]">
      <slot name="actions" />
    </div>
  </header>
</template>

<style scoped>
.jc-page-head__sub {
  font-size: var(--jc-fs-caption);
  line-height: 1.4;
}
/* 只有 #actions 时也靠右（与有 sub 时同一落位） */
.jc-page-head__actions {
  margin-left: auto;
}
</style>