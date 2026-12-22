<script setup lang="ts">
import { computed, ref } from 'vue'
import BaseIcon from './BaseIcon.vue'

/**
 * 密码输入框(W1b): 锁图标 + 密码 input + 可见性眼睛按钮(type 切换)。
 * - 外壳(auth 表单外层、ManageFormField、页面容器)由调用方保留, 本件只收编
 *   「图标+眼睛+type 切换」的复制(Login、Register、Activate、Reset);
 * - 可见性状态归页面(v-model:visible): Register/Activate/Reset 的确认密码框跟随同一
 *   showPwd, 不能收进组件内部;
 * - 其余 attrs(placeholder/autocomplete/maxlength/@keydown.enter/@change/@focus/
 *   tabindex)全部透传到内部 input; data-focusable 固定为 true(各处原样);
 * - defineExpose({ input }): 登录页 syncAutofill 需要读原生 input 值(浏览器 autofill
 *   不触发 v-model 的 input event, 提交时从 DOM 兜底同步)。
 * 视觉: 圆角胶囊输入 + 左锁右眼(uno 工具类, 4 页同一款)。
 */
defineOptions({ inheritAttrs: false })

const props = defineProps<{
  modelValue: string
  /** 可见性(v-model:visible) —— 页面级状态 */
  visible: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: string]
  'update:visible': [value: boolean]
}>()

const inputType = computed(() => (props.visible ? 'text' : 'password'))

const inputEl = ref<HTMLInputElement | null>(null)
defineExpose({ input: inputEl })
</script>

<template>
  <div class="relative">
    <BaseIcon
      name="lock"
      size="18px"
      class="absolute left-[var(--jc-space-3)] top-1/2 -translate-y-1/2 text-muted"
    />
    <input
      v-bind="$attrs"
      ref="inputEl"
      :value="modelValue"
      :type="inputType"
      class="jc-field w-full bg-[var(--jc-field-bg)] text-primary border border-transparent rounded-[var(--jc-radius-full)] pl-[var(--jc-space-10)] pr-[var(--jc-space-10)] py-[var(--jc-space-3)] text-sm outline-none focus:border-ctrl-focus transition"
      data-focusable="true"
      @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)"
    />
    <button
      type="button"
      class="absolute right-[var(--jc-space-3)] top-1/2 -translate-y-1/2 text-muted hover:text-primary"
      data-focusable="true"
      aria-label="切换密码可见性"
      @click="emit('update:visible', !visible)"
    >
      <BaseIcon :name="visible ? 'eye-off' : 'eye'" size="18px" />
    </button>
  </div>
</template>
