<script setup lang="ts">
/**
 * ManagePanel —— 管理端「分区卡」唯一壳（设计稿 .panel，2026-12-18 后台统一口径）
 *
 * 设置页 / 表单页 / 仪表盘分区的卡壳一次收口：
 *   bg-surface + rounded-card + shadow-card + 纵向节奏 + 标题行（title / desc / #actions）。
 * 页面级标题请用 ManagePageHeader；这里是卡内分区标题（旧写法：每页手写
 * `<section class="bg-surface rounded-card shadow-card p-[var(--jc-space-6)] flex flex-col gap-...">` + 手写 `<h2>`）。
 */
defineProps<{
  /** 分区标题（旧 h2 text-lg） */
  title?: string
  /** 标题下的一行说明 */
  desc?: string
}>()
</script>

<template>
  <section
    class="jc-panel bg-surface rounded-card shadow-card p-[var(--jc-space-4)] md:p-[var(--jc-space-6)] flex flex-col gap-[var(--jc-space-4)] min-w-0"
  >
    <header
      v-if="title || desc || $slots.title || $slots.desc || $slots.actions"
      class="flex flex-wrap items-start justify-between gap-[var(--jc-space-3)]"
    >
      <div class="min-w-0">
        <h2 v-if="title" class="jc-panel__title text-primary">{{ title }}</h2>
        <slot name="title" />
        <p v-if="desc" class="jc-panel__desc text-muted">{{ desc }}</p>
        <p v-else-if="$slots.desc" class="jc-panel__desc text-muted"><slot name="desc" /></p>
      </div>
      <div v-if="$slots.actions" class="flex items-center flex-wrap gap-[var(--jc-space-2)] shrink-0">
        <slot name="actions" />
      </div>
    </header>
    <slot />
  </section>
</template>

<style scoped>
/* 顶部 1px 渐变高光（设计稿 .panel::before，2026-12-18 二次升级） */
.jc-panel {
  position: relative;
  /* 四边 1px 描边环（设计稿 .panel: inset 0 0 0 1px var(--b-subtle)） */
  box-shadow: var(--jc-shadow-card);
}
.jc-panel::before {
  content: '';
  position: absolute;
  inset: 0 0 auto 0;
  height: 1px;
  border-radius: inherit;
  pointer-events: none;
  background: linear-gradient(90deg, transparent, var(--jc-border-default), transparent);
}
.jc-panel__title {
  font-size: var(--jc-fs-md);
  font-weight: var(--jc-fw-semibold);
  line-height: 1.3;
}
.jc-panel__desc {
  margin-top: var(--jc-space-1);
  font-size: var(--jc-fs-caption);
  line-height: 1.45;
}
</style>