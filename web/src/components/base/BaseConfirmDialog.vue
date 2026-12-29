<script setup lang="ts">
import { nextTick, watch } from 'vue'
import BaseDialog from '@/components/base/BaseDialog.vue'
import BaseButton from '@/components/base/BaseButton.vue'
import { answerConfirm, confirmState } from '@/composables/useConfirm'

// 弹窗打开后自动聚焦"确认"按钮: 遥控器/键盘可直接按 OK 确认(无需先用方向键找焦点),
// 续播提示等场景体验更顺; 鼠标端聚焦确认键也是标准行为。延时让 Teleport/过渡渲染完成。
watch(
  () => confirmState.visible,
  (v) => {
    if (!v) return
    nextTick(() => {
      window.setTimeout(() => {
        document.querySelector<HTMLElement>('.jc-confirm-ok')?.focus()
      }, 50)
    })
  }
)
</script>

<template>
  <BaseDialog
    :visible="confirmState.visible"
    :title="confirmState.title"
    :width="confirmState.small ? '360px' : '420px'"
    :compact-title="confirmState.small"
    :close-on-overlay="false"
    :hide-body="!confirmState.desc"
    @update:visible="(v) => !v && answerConfirm(false)"
  >
    <!-- 正文（2026-12-28 用户：确认弹窗正文太大）—— 统一用正文字号 --jc-fs-base(16px)，
         不再用 fs-md(18px)；whitespace-pre-line 让 desc 里的 \n 真换行（长文案分行写，
         以前整段糊成一块）。 -->
    <p
      v-if="confirmState.desc"
      class="text-secondary whitespace-pre-line text-[length:var(--jc-fs-base)]"
      :class="confirmState.small
        ? 'leading-[var(--jc-lh-normal)]'
        : 'leading-[var(--jc-lh-relaxed)]'"
    >
      {{ confirmState.desc }}
    </p>
    <template #footer>
      <BaseButton size="sm" variant="ghost" @click="answerConfirm(false)">
        {{ confirmState.cancelText }}
      </BaseButton>
      <BaseButton
        class="jc-confirm-ok"
        size="sm"
        :variant="confirmState.danger ? 'danger' : 'gradient'"
        @click="answerConfirm(true)"
      >
        {{ confirmState.okText }}
      </BaseButton>
    </template>
  </BaseDialog>
</template>
