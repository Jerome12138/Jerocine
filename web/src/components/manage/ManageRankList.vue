<script setup lang="ts">
import { RouterLink } from 'vue-router'
import BaseImage from '@/components/base/BaseImage.vue'

/**
 * ManageRankList —— 管理端排行榜行（设计稿 .rank-row，2026-12-18）
 *
 * 一行：序号（18px 灰）+ 可选封面 + 名称 + 右侧值。用于 埋点 Top 榜 / 仪表盘榜单。
 * 传了 `to` 的行渲染成 RouterLink（可点进详情）。
 *
 *   <ManageRankList :items="hotFilms.map(f => ({ key: f.mid, name: f.name, value: f.count, cover: f.cover, to: ... }))" />
 */
export interface ManageRankItem {
  key?: string | number
  name: string
  /** 右侧值（已格式化好的文案或数字） */
  value?: string | number
  /** 传了就整行可点（RouterLink） */
  to?: string | { path: string; query?: Record<string, string | number> }
  /** 可选海报（40×54，BaseImage 渲染） */
  cover?: string
}

withDefaults(
  defineProps<{
    items: ManageRankItem[]
    /** 空态文案 */
    emptyText?: string
  }>(),
  { emptyText: '暂无数据' }
)
</script>

<template>
  <ol class="jc-rank">
    <li v-if="items.length === 0" class="jc-rank__empty text-muted">{{ emptyText }}</li>
    <li v-for="(it, i) in items" :key="it.key ?? i" class="min-w-0">
      <component
        :is="it.to ? RouterLink : 'div'"
        :to="it.to"
        class="jc-rank__row"
        :class="{ 'jc-rank__row--link': !!it.to }"
      >
        <span class="jc-rank__n">{{ i + 1 }}</span>
        <span v-if="it.cover !== undefined" class="jc-rank__cover shrink-0">
          <BaseImage :src="it.cover" :alt="it.name" ratio="40/54" rounded="rounded-[var(--jc-radius-sm)]" />
        </span>
        <span class="jc-rank__nm">{{ it.name }}</span>
        <span v-if="it.value !== undefined" class="jc-rank__v shrink-0">{{ it.value }}</span>
      </component>
    </li>
  </ol>
</template>

<style scoped>
/* 设计稿 .rank-row: 行高 13px, 8px 上下内距, 行间 1px 分隔线, 末行无线 */
.jc-rank__row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: var(--jc-space-2) 0;
  border-bottom: 1px solid var(--jc-border-subtle);
  font-size: var(--jc-fs-caption);
  color: inherit;
  text-decoration: none;
}
li:last-child .jc-rank__row {
  border-bottom: 0;
}
.jc-rank__row--link:hover .jc-rank__nm {
  color: var(--jc-text-primary);
}
.jc-rank__n {
  width: 18px;
  flex: none;
  font-size: var(--jc-fs-badge);
  color: var(--jc-text-disabled);
  font-weight: var(--jc-fw-bold);
  font-variant-numeric: tabular-nums;
}
.jc-rank__cover {
  width: 40px;
}
.jc-rank__nm {
  flex: 1;
  color: var(--jc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.jc-rank__v {
  color: var(--jc-text-muted);
  font-size: var(--jc-fs-xs);
  font-variant-numeric: tabular-nums;
}
.jc-rank__empty {
  padding: var(--jc-space-6);
  text-align: center;
  font-size: var(--jc-fs-caption);
}
</style>