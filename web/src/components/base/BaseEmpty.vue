<script setup lang="ts">
// 显式导入: 不依赖 unplugin 自动注册(复核 #16, 与 BaseDialog 同步补齐)
import BaseIcon from '@/components/base/BaseIcon.vue'

interface Props {
  title?: string
  description?: string
  /** 强制隐藏默认图标（用 slot:icon 替换） */
  hideIcon?: boolean
  /** 视觉形态：default（全站现款，大图标）/ panel（设计稿 .empty：虚线边 + 30px 图标，管理端表格空态用） */
  variant?: 'default' | 'panel'
}

const props = withDefaults(defineProps<Props>(), {
  title: '暂无内容',
  description: '',
  hideIcon: false,
  variant: 'default'
})
</script>

<template>
  <div
    class="jc-empty flex flex-col items-center justify-center text-center"
    :class="
      props.variant === 'panel'
        ? 'jc-empty--panel gap-[var(--jc-space-2)]'
        : 'py-[var(--jc-space-12)] px-[var(--jc-space-4)] gap-[var(--jc-space-3)]'
    "
    role="status"
    aria-live="polite"
  >
    <slot name="icon">
      <BaseIcon
        v-if="!hideIcon"
        name="search"
        :size="props.variant === 'panel' ? '30px' : '80px'"
        class="text-muted"
        :class="props.variant === 'panel' ? '' : 'opacity-70'"
      />
    </slot>
    <slot name="title">
      <h3
        class="font-[var(--jc-fw-semibold)] text-primary"
        :class="props.variant === 'panel' ? 'text-[length:var(--jc-fs-sm)]' : 'text-[length:var(--jc-fs-lg)]'"
      >
        {{ title }}
      </h3>
    </slot>
    <slot name="description">
      <p
        v-if="description"
        class="text-muted max-w-md"
        :class="props.variant === 'panel' ? 'text-[length:var(--jc-fs-caption)]' : 'text-[length:var(--jc-fs-md)]'"
      >
        {{ description }}
      </p>
    </slot>
    <div v-if="$slots.action" class="mt-[var(--jc-space-4)]">
      <slot name="action" />
    </div>
  </div>
</template>

<style scoped>
/* 设计稿 .empty（panel 形态）: 虚线边 + 圆角 xl + 30px 图标 + 14/12.5 两行 */
.jc-empty--panel {
  border: 1px dashed var(--jc-border-default);
  border-radius: var(--jc-radius-xl);
  padding: 34px 20px;
}
</style>
