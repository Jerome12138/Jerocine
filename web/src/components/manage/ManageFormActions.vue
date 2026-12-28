<script setup lang="ts">
import ManageButton from '@/components/manage/ManageButton.vue'

/**
 * ManageFormActions — 弹窗/卡片表单 footer 原子（§C8#2）。
 * 收口 11 处手写「ghost 左钮 + 渐变提交钮」footer（UserResetPassword/FilmClassForm/
 * BannerForm/LiveSourceForm/UserForm/RegisterReject/TelemetryResolve/MailConfig/
 * DanmuConfig/SiteConfig×2），各类视觉漂移（间距档/上内距/吸底/primary 变体/点击驱动）
 * 以 props 保真保留，不做归一。
 *
 * - 左钮（cancelText）：语义上是「取消/重置/清除」动作位，动作由宿主绑 @cancel 接走；
 *   传空串 = 不渲染左钮（SiteConfig TMDB 未存 Key 时原款只留保存钮）。
 * - 提交钮：默认 variant=gradient + 原生 type=submit（表单 @submit 驱动，与原款一致）；
 *   TelemetryResolve 原款为实色 primary（confirmVariant）；LiveSource/Danmu/TMDB 保存 Key
 *   三处为点击驱动（confirmType="button" + 宿主 @confirm）。
 * - busy 只作用于提交钮 loading（ManageButton loading 期吞点击，防重复提交）。
 */
interface Props {
  /** 提交钮 loading（提交中禁点） */
  busy?: boolean
  /** 左钮文案；传空串不渲染左钮（默认「取消」） */
  cancelText?: string
  /** 提交钮文案 */
  confirmText: string
  /** 卡片内长表单吸底：mt-auto（DanmuConfig/SiteConfig 卡三处原款） */
  sticky?: boolean
  /** 双钮间距档：2=8px（短弹窗三处原款）/ 3=12px（默认，其余原款） */
  gap?: 2 | 3
  /** footer 上内距 pt-2（弹窗表单四款原款；卡片类不带） */
  pt?: boolean
  /** 左钮禁用（SiteConfig TMDB 清除钮 keyBusy/loadError 原款） */
  cancelDisabled?: boolean
  /** 提交钮禁用（SiteConfig 读档失败原款） */
  confirmDisabled?: boolean
  /** 提交钮 variant：gradient（默认）/ primary（TelemetryResolve 原款实色） */
  confirmVariant?: 'gradient' | 'primary'
  /** 提交钮原生 type：submit（默认，表单 @submit 驱动）/ button（点击驱动） */
  confirmType?: 'submit' | 'button'
  /** 底部操作卡形态（设计稿 .sticky-actions：独立卡片 + 左侧 note + spacer + 按钮） */
  bar?: boolean
  /** 操作卡左侧说明文字（仅 bar 形态） */
  note?: string
  /**
   * 弹窗底部吸附（2026-12-28 用户：弹窗底部按钮应该独立于内容区，不能被滚动内容遮住）。
   * 贴住滚动容器底部（sticky），并用负外边距抵消 ManageSheet 内容区的 p-5，
   * 做成一整条底部操作条（无分割线）；内容再长按钮也恒可见。
   */
  dock?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  busy: false,
  cancelText: '取消',
  sticky: false,
  gap: 3,
  pt: false,
  cancelDisabled: false,
  confirmDisabled: false,
  confirmVariant: 'gradient',
  confirmType: 'submit',
  bar: false,
  note: '',
  dock: false
})

const emit = defineEmits<{
  /** 左钮点击（取消/重置/清除动作由宿主接） */
  (e: 'cancel'): void
  /** 提交钮点击（confirmType=button 时宿主必绑；type=submit 时由表单 @submit 接管，此事件无人监听亦无害） */
  (e: 'confirm'): void
}>()
</script>

<template>
  <div
    :class="
      props.bar
        ? 'jc-form-actions-bar'
        : props.dock
          ? [
              'jc-form-actions-dock',
              props.gap === 2 ? 'gap-[var(--jc-space-2)]' : 'gap-[var(--jc-space-3)]'
            ]
          : [
              'flex justify-end',
              props.gap === 2 ? 'gap-[var(--jc-space-2)]' : 'gap-[var(--jc-space-3)]',
              props.pt ? 'pt-[var(--jc-space-2)]' : '',
              props.sticky ? 'mt-auto' : ''
            ]
    "
  >
    <span v-if="props.bar && props.note" class="jc-form-actions-bar__note text-muted">{{ props.note }}</span>
    <span v-if="props.bar" class="flex-1" />
    <ManageButton
      v-if="props.cancelText !== ''"
      variant="ghost"
      type="button"
      :disabled="props.cancelDisabled"
      @click="emit('cancel')"
    >
      {{ props.cancelText }}
    </ManageButton>
    <ManageButton
      :variant="props.confirmVariant"
      :type="props.confirmType"
      :loading="props.busy"
      :disabled="props.confirmDisabled"
      @click="emit('confirm')"
    >
      {{ props.confirmText }}
    </ManageButton>
  </div>
</template>

<style scoped>
/* 设计稿 .sticky-actions: 卡片面 + 圆角 + 内描边，padding 12px 18px，按钮间距 10px */
.jc-form-actions-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 12px 18px;
  margin-top: 4px;
  background: var(--jc-bg-surface);
  border-radius: var(--jc-radius-md);
  box-shadow: inset 0 0 0 1px var(--jc-border-subtle);
}
.jc-form-actions-bar__note {
  font-size: var(--jc-fs-badge);
}
/* 弹窗底部吸附条：贴住滚动容器底部 + 负外边距抵消 ManageSheet 内容区 p-5 → 整条 footer
   2026-12-28 用户：不加分割线；按钮不能离弹窗底边太远（之前 bottom:0 会被内容区的下内距
   顶上去，实测按钮距弹窗底边 40px → 现在用 bottom 负值抵消，16px）。 */
.jc-form-actions-dock {
  position: sticky;
  bottom: calc(var(--jc-space-5) * -1);
  z-index: 1;
  display: flex;
  justify-content: flex-end;
  margin: var(--jc-space-2) calc(var(--jc-space-5) * -1) calc(var(--jc-space-5) * -1);
  padding: var(--jc-space-3) var(--jc-space-5) var(--jc-space-4);
  background: var(--jc-bg-surface);
}
</style>
