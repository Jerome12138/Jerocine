<script setup lang="ts">
import BaseImage from '@/components/base/BaseImage.vue'

/**
 * ManageEntityCell —— 表格「名称」单元格（设计稿 .tbl .name，2026-12-18）
 *
 * 30×40 缩略图（可选）+ 名称（13px 粗体，超长省略）+ 副标（ID / 分类等，11px 灰）。
 * 用在 ManageTable 的 #cell 里，取代每页手写「图一列 + 名称一列」或纯文本名称格。
 *
 *   <ManageEntityCell :title="row.name" :sub="`ID ${row.mid}`" :image="row.cover" />
 */
withDefaults(
  defineProps<{
    title: string
    /** 副标（如 `ID 10482`）；不传不渲染 */
    sub?: string
    /** 缩略图 URL；传空串/不传 = 不渲染缩略图列 */
    image?: string
  }>(),
  { sub: '', image: undefined }
)
</script>

<template>
  <div class="jc-entity flex items-center gap-[10px] min-w-0">
    <span v-if="image !== undefined" class="jc-entity__thumb shrink-0">
      <BaseImage :src="image" :alt="title" ratio="30/40" rounded="rounded-[var(--jc-radius-sm)]" />
    </span>
    <span class="min-w-0 flex flex-col leading-tight">
      <b class="jc-entity__title">{{ title }}</b>
      <slot name="sub">
        <i v-if="sub" class="jc-entity__sub">{{ sub }}</i>
      </slot>
    </span>
  </div>
</template>

<style scoped>
/* 设计稿 .tbl .name: 30×40 缩略 + 名称（粗体 600，最多 190 省略）+ 副标 11px */
.jc-entity__thumb {
  width: 30px;
}
.jc-entity__title {
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-semibold);
  font-size: var(--jc-fs-caption);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 190px;
}
.jc-entity__sub {
  font-style: normal;
  font-size: var(--jc-fs-badge);
  color: var(--jc-text-disabled);
}
</style>