<script setup lang="ts">
import ManageButton from '@/components/manage/ManageButton.vue'

/**
 * ManageBatchBar —— 表格批量操作条（设计稿 .batchbar，2026-12-18）
 *
 * 选中行之后出现的横条：已选 N 项 + 批量动作（默认插槽）+ 取消选择。
 * 未选中（count=0）时整条不渲染 —— 页面只写 `<ManageBatchBar :count="picked.length" @clear="picked = []">动作按钮</ManageBatchBar>`。
 * 视觉：淡强调底（--jc-bg-selected）+ 左侧 2px 强调条（--jc-brand-purple）+ 圆角，与选中行同色系。
 */
withDefaults(
  defineProps<{
    /** 已选条数；<=0 时不渲染 */
    count: number
    /** 量词（默认「项」） */
    noun?: string
    /** 是否显示「取消选择」按钮，默认 true */
    clearable?: boolean
  }>(),
  { noun: '项', clearable: true }
)

const emit = defineEmits<{ (e: 'clear'): void }>()
</script>

<template>
  <div v-if="count > 0" class="jc-batchbar" role="status">
    <span class="text-[length:var(--jc-fs-caption)] text-primary whitespace-nowrap">
      已选 <b class="tabular-nums font-[var(--jc-fw-semibold)]">{{ count }}</b> {{ noun }}
    </span>
    <div class="flex flex-wrap items-center gap-[var(--jc-space-2)]">
      <slot />
    </div>
    <span class="flex-1" />
    <ManageButton v-if="clearable" variant="ghost" size="sm" @click="emit('clear')">取消选择</ManageButton>
  </div>
</template>

<style scoped>
/* 设计稿 .batchbar: 淡选中底 + 左 2px 强调条 + 圆角 11px */
.jc-batchbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--jc-space-3);
  padding: var(--jc-space-2) 14px;
  border-radius: var(--jc-radius-md);
  background-color: var(--jc-bg-selected);
  box-shadow: inset 2px 0 0 var(--jc-brand-purple);
}
</style>