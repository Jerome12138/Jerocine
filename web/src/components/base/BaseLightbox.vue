<script setup lang="ts">
import { computed, onBeforeUnmount, watch } from 'vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import { acquireOverlay, releaseOverlay, isTopOverlay } from '@/composables/useOverlayStack'

/**
 * 图片点击放大(lightbox) —— 全屏遮罩 + 原图等比 contain + 点击空白/ESC 关闭。
 *
 * 用法:
 *   <BaseLightbox v-model:src="previewSrc" :alt="previewAlt" />
 *   点击缩略图时 previewSrc = url 即打开, 置空字符串即关闭。
 *
 * 设计为单图预览(管理页图片核对场景); 不引入左右切换/缩放等重逻辑。
 *
 * 点遮罩关闭例外：图片预览属于「信息展示」类（没有表单输入会丢），2026-12-28 弹窗默认关掉点遮罩关闭时
 * 这里保留点空白关闭。
 */
interface Props {
  /** 当前预览的图片地址; 空串/undefined = 关闭 */
  src: string
  /** 无障碍/标题 alt */
  alt?: string
}
const props = withDefaults(defineProps<Props>(), { alt: '' })

const emit = defineEmits<{
  (e: 'update:src', v: string): void
}>()

const visible = computed(() => !!props.src)

/** 本实例在弹层栈中的层序; null = 未打开 */
let overlaySeq: number | null = null

function releaseOverlaySlot(): void {
  if (overlaySeq !== null) {
    releaseOverlay(overlaySeq)
    overlaySeq = null
  }
}

function close(): void {
  emit('update:src', '')
}

function onKeydown(e: KeyboardEvent): void {
  // ESC 只归属最顶层弹层(复核 #7); 归属判断由栈承担, 不再 stopPropagation
  if (e.key === 'Escape' && overlaySeq !== null && isTopOverlay(overlaySeq)) {
    close()
  }
}

watch(
  visible,
  (v) => {
    if (v) {
      window.addEventListener('keydown', onKeydown)
      overlaySeq = acquireOverlay()
    } else {
      window.removeEventListener('keydown', onKeydown)
      releaseOverlaySlot()
    }
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  releaseOverlaySlot()
})
</script>

<template>
  <Teleport to="body">
    <Transition name="jc-lightbox">
      <div
        v-if="visible"
        class="jc-lightbox fixed inset-0 flex items-center justify-center"
        :style="{ zIndex: 'var(--jc-z-modal)' }"
        role="dialog"
        aria-modal="true"
        aria-label="图片预览"
        @click.self="close"
      >
        <img
          :src="src"
          :alt="alt"
          class="jc-lightbox__img"
          @click.stop
        />
        <button
          type="button"
          class="jc-lightbox__close"
          aria-label="关闭预览"
          data-focusable="true"
          tabindex="0"
          @click="close"
        >
          <BaseIcon name="close" size="22px" />
        </button>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.jc-lightbox {
  background-color: var(--jc-scrim-strong);
  backdrop-filter: blur(4px);
  padding: var(--jc-space-6);
}
.jc-lightbox__img {
  max-width: min(96vw, 1400px);
  max-height: 92vh;
  object-fit: contain;
  border-radius: var(--jc-radius-sm);
  box-shadow: 0 16px 48px var(--jc-shadow-tint);
  cursor: default;
}
.jc-lightbox__close {
  position: absolute;
  top: var(--jc-space-4);
  right: var(--jc-space-4);
  width: 44px;
  height: 44px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 9999px;
  border: none;
  background-color: var(--jc-bg-active);
  color: var(--jc-on-accent);
  cursor: pointer;
  transition: background-color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-lightbox__close:hover {
  background-color: var(--jc-on-media-active);
}
.jc-lightbox-enter-active,
.jc-lightbox-leave-active {
  transition: opacity var(--jc-dur-base) var(--jc-ease-standard);
}
.jc-lightbox-enter-from,
.jc-lightbox-leave-to {
  opacity: 0;
}
</style>
