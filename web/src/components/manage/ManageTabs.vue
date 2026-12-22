<script setup lang="ts" generic="V extends string | number = string">
/**
 * 统一页签形态（复核 #13 / 规格 §3.3）:
 *  - segment（默认）= 胶囊组，逐像素照抄仪表盘在线明细手写胶囊（D①: pill 渐变按钮组已删除）
 *  - underline = 下划线 tab（底边框高亮）
 * 无障碍: role=tablist/tab + aria-selected; 一切项恒 data-focusable（遥控器/键盘）。
 */
export interface TabItem<V2 extends string | number = string> {
  value: V2
  label: string
  /** 可选计数徽标 */
  count?: number
}

// generic V 经 defineProps 内联对象类型引用(独立 interface 引用泛型参数 vue-tsc 解析不到);
// TabItem 供页面 import type 复用(value 类型收窄用)
const props = withDefaults(
  defineProps<{
    modelValue: V
    tabs: TabItem<V>[]
    /** 'segment' = 胶囊组（默认）; 'underline' = 下划线 tab; 'chip' = 设计稿 .chip 筛选片 */
    variant?: 'segment' | 'underline' | 'chip'
  }>(),
  { variant: 'segment' }
)
const emit = defineEmits<{ 'update:modelValue': [value: V] }>()

function onSelect(value: V): void {
  emit('update:modelValue', value)
}
</script>

<template>
  <div
    v-if="props.variant === 'underline'"
    class="jc-tabs--underline flex items-center gap-[var(--jc-space-2)] border-b border-subtle"
    role="tablist"
  >
    <button
      v-for="t in props.tabs"
      :key="String(t.value)"
      type="button"
      role="tab"
      class="jc-tab px-[var(--jc-space-4)] py-[var(--jc-ctrl-py)] text-[length:var(--jc-ctrl-fs)] transition-colors border-b-2 -mb-px inline-flex items-center gap-[var(--jc-space-1)]"
      :class="
        props.modelValue === t.value
          ? 'jc-tab--active border-[var(--jc-action)] text-[var(--jc-action)] font-[var(--jc-fw-medium)]'
          : 'border-transparent text-muted hover:text-primary'
      "
      :aria-selected="props.modelValue === t.value"
      data-focusable="true"
      @click="onSelect(t.value)"
    >
      {{ t.label }}
      <span v-if="t.count !== undefined && t.count > 0" class="jc-tabs__count text-xs text-muted">
        {{ t.count }}
      </span>
    </button>
  </div>

  <!-- segment（默认）: 胶囊页签 —— 2026-11-05 起**全绑令牌**（高 sm/标准/lg、字号、内外距随三档自适应）；
       激活 bg-surface+shadow / 未激活 text-secondary 的视觉规则不变；容器 p-0.5 保持；
       w-fit 防止被 flex 列父容器(flex-col 默认 stretch)拉满整行(2026-11-05 轮播管理页反馈), 行内父容器不受影响 -->
  <!-- chip（设计稿 .chip，2026-12-18）: 状态筛选片 —— 高/内距/全圆走 --jc-chip-* 令牌，高 30 在 token 档位内 -->
  <div
    v-else-if="props.variant === 'chip'"
    class="jc-chips flex flex-wrap items-center gap-[var(--jc-space-2)]"
    role="tablist"
  >
    <button
      v-for="t in props.tabs"
      :key="String(t.value)"
      type="button"
      role="tab"
      class="jc-chip inline-flex items-center h-[var(--jc-chip-height)] px-[var(--jc-chip-padding-x)] rounded-[var(--jc-chip-radius)] text-[length:var(--jc-fs-caption)] whitespace-nowrap transition-colors"
      :class="props.modelValue === t.value ? 'jc-chip--on' : ''"
      :aria-selected="props.modelValue === t.value"
      data-focusable="true"
      @click="onSelect(t.value)"
    >
      {{ t.label }}
      <span v-if="t.count !== undefined && t.count > 0" class="jc-tabs__count ml-1">{{ t.count }}</span>
    </button>
  </div>

  <!-- segment（默认）= 设计稿 .mseg 分段按钮（2026-12-18 对齐）: 容器淡底+细边+内衬 2px; 选中淡 action 底 -->
  <div v-else class="jc-mseg flex w-fit items-center" role="tablist">
    <button
      v-for="t in props.tabs"
      :key="String(t.value)"
      type="button"
      role="tab"
      class="jc-mseg__btn transition-colors"
      :class="{ 'jc-mseg__btn--on': props.modelValue === t.value }"
      :aria-selected="props.modelValue === t.value"
      data-focusable="true"
      @click="onSelect(t.value)"
    >
      {{ t.label }}
      <span v-if="t.count !== undefined && t.count > 0" class="jc-tabs__count">（{{ t.count }}）</span>
    </button>
  </div>
</template>

<style scoped>
/* 设计稿 .mseg（分段页签）：容器 rgba(255,255,255,.05) + 1px 细边 + p2px；按钮 12px / 3px 9px / 6px 圆角；
   选中：淡 action 底 + 主文字 + 600（原白胶囊 bg-surface+shadow 废止） */
.jc-mseg {
  gap: 2px;
  padding: 2px;
  border-radius: var(--jc-radius-md);
  background-color: var(--jc-bg-hover);
  border: 1px solid var(--jc-border-subtle);
}
.jc-mseg__btn {
  padding: 3px 9px;
  border-radius: var(--jc-radius-sm);
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
  white-space: nowrap;
}
.jc-mseg__btn:hover {
  color: var(--jc-text-primary);
}
.jc-mseg__btn--on,
.jc-mseg__btn--on:hover {
  background-color: var(--jc-bg-selected);
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-semibold);
}

/* 设计稿 .chip（筛选片）: 未选 卡片面 + 内描边; 悬停淡底; 选中 action-soft 底 + 1px 实边 */
.jc-chip {
  background-color: var(--jc-bg-surface);
  color: var(--jc-text-secondary);
  box-shadow: inset 0 0 0 1px var(--jc-border-default);
}
.jc-chip:hover {
  background-color: var(--jc-bg-hover);
  color: var(--jc-text-primary);
}
.jc-chip--on,
.jc-chip--on:hover {
  background-color: var(--jc-action-soft);
  color: var(--jc-action-soft-ink);
  box-shadow: inset 0 0 0 1px var(--jc-action);
  font-weight: var(--jc-fw-semibold);
}
</style>
