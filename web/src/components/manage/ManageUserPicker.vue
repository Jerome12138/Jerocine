<script setup lang="ts">
import { computed, ref } from 'vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import ManageCheckbox from './ManageCheckbox.vue'
import { useDismiss } from '@/composables/useDismiss'

/**
 * ManageUserPicker —— 管理端「已有用户」多选**下拉选择器**（2026-12-28 改版：用户要求用 select 组件）。
 *
 * 为什么有它：APK 版本页的「灰度白名单」原先是一个手输用户 ID 的输入框；
 * 用户口径「直接按选择器展示系统已有用户名，直接选择就行，不用分多个输入框，不开放手输，可多选」，
 * 后又明确「灰度白名单请用 select 组件」—— 所以做成和 ManageSelect 同外观的下拉：
 * 触发钮（显示已选用户名 / 未选）+ 下拉里一列复选框（系统已有用户名），点勾选即选，点外面收起。
 *
 * 口径：
 * - 只展示调用方给的用户列表（`users`），**没有任何可输入 ID 的文本框** —— 手抄 ID 容易错；
 * - 多选（复选框，下拉不自动收起），选中值以**用户 ID 的字符串**回传（与 `app_version.whitelist` 落库口径一致）；
 * - 浮层外点 / ESC 收起走 useDismiss（与 ManageSelect 同一套弹层关闭语义）。
 */
export interface UserPickItem {
  id: number
  userName: string
}

interface Props {
  /** 已选用户 ID（字符串，与 app_version.whitelist 一致） */
  modelValue: string[]
  users: UserPickItem[]
  disabled?: boolean
  emptyText?: string
  /** 一个都没选时触发钮上的占位文案 */
  placeholder?: string
}

const props = withDefaults(defineProps<Props>(), {
  disabled: false,
  emptyText: '暂无可选用户',
  placeholder: '未选（全量可见）'
})
const emit = defineEmits<{ 'update:modelValue': [value: string[]] }>()

const open = ref(false)
const rootRef = ref<HTMLElement | null>(null)

useDismiss(rootRef, open, () => {
  open.value = false
})

/** 已选用户名（按 users 顺序；找不到的 id 在这里不显示，但也不丢值） */
const selectedNames = computed(() =>
  props.users.filter((u) => props.modelValue.includes(String(u.id))).map((u) => u.userName)
)

function toggleOpen(): void {
  if (props.disabled) return
  open.value = !open.value
}

function isOn(id: number): boolean {
  return props.modelValue.includes(String(id))
}

function onToggle(id: number, on: boolean): void {
  const key = String(id)
  const next = props.modelValue.filter((v) => v !== key)
  if (on) next.push(key)
  emit('update:modelValue', next)
}
</script>

<template>
  <div ref="rootRef" class="relative">
    <button
      type="button"
      role="combobox"
      aria-haspopup="listbox"
      :aria-expanded="open"
      :disabled="props.disabled"
      :data-focusable="props.disabled ? undefined : 'true'"
      class="jc-field jc-user-picker__trigger w-full flex items-center justify-between gap-[var(--jc-space-2)] bg-[var(--jc-field-bg)] text-primary border border-transparent rounded-[var(--jc-ctrl-radius)] outline-none focus:border-ctrl-focus focus:shadow-focus transition disabled:opacity-50 disabled:cursor-not-allowed h-[var(--jc-ctrl-h)] px-[var(--jc-ctrl-px)] text-[length:var(--jc-ctrl-fs)]"
      @click="toggleOpen"
    >
      <span class="truncate" :class="{ 'text-muted': !selectedNames.length }">
        {{ selectedNames.length ? selectedNames.join('、') : props.placeholder }}
      </span>
      <BaseIcon name="chevron-down" size="14px" class="shrink-0 text-secondary" />
    </button>

    <div
      v-if="open"
      role="listbox"
      aria-multiselectable="true"
      class="jc-user-picker__panel absolute top-full left-0 mt-1 z-50 w-full max-h-[260px] overflow-auto rounded-lg border border-subtle bg-surface shadow-lg py-1"
      @click.stop
    >
      <p v-if="!props.users.length" class="px-[var(--jc-ctrl-px)] py-[var(--jc-ctrl-py)] text-xs text-muted">
        {{ props.emptyText }}
      </p>
      <div
        v-for="u in props.users"
        :key="u.id"
        class="jc-user-picker__item px-[var(--jc-ctrl-px)] py-[var(--jc-ctrl-py)] hover:bg-[var(--jc-bg-hover)]"
      >
        <ManageCheckbox
          :model-value="isOn(u.id)"
          :disabled="props.disabled"
          @update:model-value="(v: boolean) => onToggle(u.id, v)"
        >{{ u.userName }}</ManageCheckbox>
      </div>
    </div>
  </div>
</template>