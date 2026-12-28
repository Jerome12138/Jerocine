<script setup lang="ts">
import { computed } from 'vue'
import ManageSelect from './ManageSelect.vue'

/**
 * ManageUserPicker —— 管理端「已有用户」多选下拉（APK 版本的灰度白名单用）。
 *
 * 用户口径（2026-12-28）：「白名单用 select 组件展示系统已有用户名，直接选择、可多选、不开放手输」。
 *
 * 2026-12-28 二改：浮层展开方向 / 多选交互（整行可点）/ 选中态 UI 全部收进 **ManageSelect 本体**
 * （业内 select 组件的常规做法），这里只做一层薄封装：
 *   1. 把 `users`（id + userName）映射成 options —— value = 用户 ID 字符串（与 `app_version.whitelist` 落库口径一致）；
 *   2. 触发钮回显**用户名**（不是 ID），未选显示占位文案；
 *   3. 不提供任何手输 ID 的入口。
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
  /** 尺寸档（与 ManageSelect 同一套 `--jc-ctrl-*` 令牌，默认 default） */
  size?: 'sm' | 'default' | 'lg'
}

const props = withDefaults(defineProps<Props>(), {
  disabled: false,
  emptyText: '暂无可选用户',
  placeholder: '请选择用户',
  size: 'default'
})
const emit = defineEmits<{ 'update:modelValue': [value: string[]] }>()

/** 用户列表 → select 选项（value 用用户 ID 的字符串形式，回传即落库口径） */
const options = computed(() => props.users.map((u) => ({ label: u.userName, value: String(u.id) })))

function onUpdate(v: string | number | (string | number)[]): void {
  emit('update:modelValue', (Array.isArray(v) ? v : [v]).map(String))
}
</script>

<template>
  <ManageSelect
    class="jc-user-picker"
    :model-value="props.modelValue"
    :options="options"
    multiple
    :size="props.size"
    :disabled="props.disabled"
    :placeholder="props.placeholder"
    :empty-text="props.emptyText"
    aria-label="灰度白名单用户"
    @update:model-value="onUpdate"
  />
</template>
