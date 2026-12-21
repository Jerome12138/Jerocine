<script setup lang="ts">
import ManageSwitch from '@/components/manage/ManageSwitch.vue'

/**
 * ManageSwitchRow —— 管理端开关行（设计稿 .switch-row，2026-12-18）
 *
 * 左：标题（13px 600）+ 说明（11.5px 灰），右：ManageSwitch；行底 1px 发丝线，末行无线。
 * 整行可点（点击翻转）—— 与设计稿「设置页 .switch-row」一致。
 *
 *   <ManageSwitchRow v-model="form.enabled" title="启用" desc="关闭后立即生效" />
 */
withDefaults(
  defineProps<{
    modelValue: boolean
    title: string
    desc?: string
    disabled?: boolean
  }>(),
  { desc: '', disabled: false }
)

const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
</script>

<template>
  <div
    class="jc-switch-row flex items-center justify-between gap-[14px]"
    :class="{ 'opacity-50': disabled }"
    role="switch"
    :aria-checked="modelValue"
    :aria-label="title"
    data-focusable="true"
    @click="!disabled && emit('update:modelValue', !modelValue)"
  >
    <div class="min-w-0">
      <b class="jc-switch-row__title">{{ title }}</b>
      <span v-if="desc" class="jc-switch-row__desc">{{ desc }}</span>
    </div>
    <ManageSwitch
      :model-value="modelValue"
      :disabled="disabled"
      @update:model-value="emit('update:modelValue', $event)"
      @click.stop
    />
  </div>
</template>

<style scoped>
/* 设计稿 .switch-row: 上下 11px、行底 1px 发丝线、末行无 */
.jc-switch-row {
  padding: 11px 0;
  border-bottom: 1px solid var(--jc-border-subtle);
  cursor: pointer;
}
.jc-switch-row:last-child {
  border-bottom: 0;
}
.jc-switch-row__title {
  display: block;
  font-size: var(--jc-fs-caption);
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-semibold);
}
.jc-switch-row__desc {
  font-size: var(--jc-fs-badge);
  color: var(--jc-text-muted);
}
</style>