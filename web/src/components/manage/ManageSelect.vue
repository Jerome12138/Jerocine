<script setup lang="ts" generic="T extends string | number | (string | number)[]">
import { computed, nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import { useDismiss } from '@/composables/useDismiss'
import { useListNavigation } from '@/composables/useListNavigation'

/**
 * ManageSelect v2(规格 §3.5/D④): 自绘浮层下拉, 替换原生 <select> 的 OS 弹层。
 * - API 向后兼容: options/placeholder/disabled/ariaLabel/原类型 emit, 9 个使用页零改动。
 * - 逻辑全部下沉共享 composables: useDismiss(外点+ESC) / useListNavigation(键盘导航)。
 * - 触发钮与 ManageInput 同族外观 + size 三档 --jc-ctrl-* 令牌(§3.6/D⑥)。
 * - a11y(R1 评审): 焦点恒留触发钮, 键盘 active 项经 aria-activedescendant 播报(option 带唯一 id)。
 * - teleport(D⑧ 预留): 弹窗内实测裁剪时浮层 Teleport 到 body + fixed 定位(触发钮几何);
 *   该模式下 useDismiss 的锚切到浮层自身(组件根覆盖不到 body 子树), 并渲染全屏遮罩
 *   拦截触发钮的再点击——否则"外点关闭 → click 冒到触发钮 → 立即重开"。
 *
 * 2026-12-28 二改（用户：展开方向/多选交互都应该是 select 组件自己的事）：
 * - **展开方向自动翻转**（参考 Element Plus / Ant Design 的 Select）：首选下方，下方装不下且上方
 *   更宽则翻到上方，并按可用空间收窄 max-height。“能不能装下”按真正的可见区算 ——
 *   最近的滚动/裁剪祖先 ∩ 视口（只算 window 高度会在弹窗里误判）。
 * - **multiple 多选**：选项行整行可点（不是只能点小方块）、选中行左侧显示复选框 + 打勾、
 *   选完不收起；单选选中行右侧打勾（两侧的选中态 UI 都对齐常见做法）。
 */
export interface SelectOption {
  label: string
  value: string | number
}

const props = withDefaults(
  defineProps<{
    modelValue: T | undefined
    options: SelectOption[]
    disabled?: boolean
    /** 多选（2026-12-28）：点整行即勾选/取消、选完不收起；modelValue 为数组 */
    multiple?: boolean
    /** modelValue 为 undefined 时触发钮显示的占位文案 */
    placeholder?: string
    /** 无 label 包裹时必填(无障碍) */
    ariaLabel?: string
    /** 尺寸档(§3.6/D⑥): 与 ManageButton/ManageInput 同一 --jc-ctrl-* 令牌, 默认 default */
    size?: 'sm' | 'default' | 'lg'
    /** D⑧: 浮层 Teleport 到 body + fixed 定位(默认 false = 内联 absolute) */
    teleport?: boolean
    /** 没有可选项时的占位文案 */
    emptyText?: string
  }>(),
  {
    disabled: false,
    multiple: false,
    size: 'default',
    teleport: false,
    emptyText: '暂无选项'
  }
)

const emit = defineEmits<{ 'update:modelValue': [value: T] }>()

const isOpen = ref(false)
const rootRef = ref<HTMLElement | null>(null)
const triggerRef = ref<HTMLButtonElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)

/** 组件内唯一前缀: option id 供 aria-activedescendant 引用, 同页多实例不能撞 id */
const uid = useId()

/** 当前选中值列表（多选取数组；单选包一层，保留 v1 语义：按 String(value) 匹配，数字 value 不被字符串化） */
const selectedValues = computed<(string | number)[]>(() => {
  if (props.multiple) {
    return Array.isArray(props.modelValue) ? (props.modelValue as (string | number)[]) : []
  }
  return props.modelValue === undefined ? [] : [props.modelValue as string | number]
})

function isSelected(opt: SelectOption): boolean {
  return selectedValues.value.some((v) => String(v) === String(opt.value))
}

/** 选中项（按 options 顺序）—— 多选是多个，单选最多一个 */
const selectedOptions = computed<SelectOption[]>(() => props.options.filter(isSelected))
const selected = computed<SelectOption | undefined>(() => selectedOptions.value[0])
const hasSelection = computed(() => selectedOptions.value.length > 0)

/** 触发钮文案: 单选 = 选中 label；多选 = 已选 label 用「、」连接；未选 = placeholder */
const triggerLabel = computed(() => {
  if (props.multiple) {
    if (selectedOptions.value.length) return selectedOptions.value.map((o) => o.label).join('、')
    return props.placeholder ?? ''
  }
  if (selected.value) return selected.value.label
  return props.modelValue === undefined ? props.placeholder : String(props.modelValue)
})

/** size 三档 → --jc-ctrl-* 令牌类(§3.6 映射表, 与 ManageButton.sizeClass 同构) */
const sizeClass = computed(() => {
  switch (props.size) {
    case 'sm':
      return 'h-[var(--jc-ctrl-h-sm)] px-[var(--jc-ctrl-px-sm)] text-[length:var(--jc-ctrl-fs-sm)]'
    case 'lg':
      return 'h-[var(--jc-ctrl-h-lg)] px-[var(--jc-ctrl-px-lg)] text-[length:var(--jc-ctrl-fs-lg)]'
    default:
      return 'h-[var(--jc-ctrl-h)] px-[var(--jc-ctrl-px)] text-[length:var(--jc-ctrl-fs)]'
  }
})

function close(): void {
  isOpen.value = false
}

function confirmIndex(index: number): void {
  const opt = props.options[index]
  if (!opt) return
  if (props.multiple) {
    // 多选：切换勾选、不收起（继续勾下一个）；回传 options 里的原始 value（保类型、按 options 顺序）
    const cur = selectedValues.value.map(String)
    const key = String(opt.value)
    const nextKeys = cur.includes(key) ? cur.filter((v) => v !== key) : [...cur, key]
    emit(
      'update:modelValue',
      props.options
        .filter((o) => nextKeys.includes(String(o.value)))
        .map((o) => o.value) as T
    )
    return
  }
  emit('update:modelValue', opt.value as T)
  close()
}

/** 键盘导航(§3.2 写一次全端复用): open 时 active=当前选中项索引 */
const { activeIndex, onKeydown: onListKeydown, open: resetActive } = useListNavigation({
  itemCount: () => props.options.length,
  initial: () => {
    const idx = props.options.findIndex((o) => isSelected(o))
    return idx < 0 ? 0 : idx
  },
  onConfirm: confirmIndex,
  onClose: close
})

/**
 * 读屏播报锚点(a11y 增强, R1 评审): 焦点恒留触发钮, 键盘 active 项经
 * aria-activedescendant 暴露给 AT —— 方向键移动时读屏器可播报当前项(WAI-ARIA listbox 模式)。
 * 仅打开态且 active 项存在时挂, 关闭/空列表不挂。
 */
const activeDescendant = computed(() => {
  if (!isOpen.value) return undefined
  const opt = props.options[activeIndex.value]
  return opt ? `jc-opt-${uid}-${activeIndex.value}` : undefined
})

// ---- 浮层定位（2026-12-28 用户：展开方向的逻辑应该是 select 组件自己的事）----
// 参考业内常见做法（Element Plus / Ant Design 的 Select）：浮层默认向下，下方装不下且上方更宽时
// 自动翻到上方（fallback placement），并按可用空间收窄 max-height。“能不能装下”按真正的
// 可见区算 —— 最近的滚动/裁剪祖先 ∩ 视口（只拿 window 高度算会在弹窗里误判）。
const PANEL_MAX = 320
const PANEL_GAP = 4
const placement = ref<'down' | 'up'>('down')
const panelMaxHeight = ref(PANEL_MAX)

/** 浮层的实际可见区域：最近的滚动/裁剪祖先 ∩ 视口 */
function clipBounds(el: HTMLElement): { top: number; bottom: number } {
  let top = 0
  let bottom = window.innerHeight
  let node: HTMLElement | null = el.parentElement
  while (node) {
    const oy = window.getComputedStyle(node).overflowY
    if (oy === 'auto' || oy === 'scroll' || oy === 'hidden' || oy === 'clip') {
      const r = node.getBoundingClientRect()
      top = Math.max(top, r.top)
      bottom = Math.min(bottom, r.bottom)
      break
    }
    node = node.parentElement
  }
  return { top, bottom }
}

function updatePlacement(): void {
  const el = triggerRef.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const clip = clipBounds(el)
  const below = clip.bottom - r.bottom - PANEL_GAP
  const above = r.top - clip.top - PANEL_GAP
  // 下面装不下一屏面板、且上面更宽敞 → 向上展开
  const up = below < Math.min(PANEL_MAX, 200) && above > below
  placement.value = up ? 'up' : 'down'
  const avail = up ? above : below
  panelMaxHeight.value = Math.max(120, Math.min(PANEL_MAX, Math.floor(avail)))
}

// ---- teleport 模式浮层定位: 触发钮几何 → fixed 坐标(+4px = 内联浮层 mt-1 同款间距) ----
const teleportPos = ref<{ top?: string; bottom?: string; left: string; width: string }>({
  top: '0px',
  left: '0px',
  width: '0px'
})
function syncTeleportPos(): void {
  const el = triggerRef.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const base = { left: `${r.left}px`, width: `${r.width}px` }
  teleportPos.value =
    placement.value === 'up'
      ? { ...base, top: 'auto', bottom: `${window.innerHeight - r.top + PANEL_GAP}px` }
      : { ...base, top: `${r.bottom + PANEL_GAP}px`, bottom: 'auto' }
}

/** 浮层内联样式：teleport 态跟触发钮的 fixed 坐标 + 动态 max-height */
const panelStyle = computed(() => ({
  ...(props.teleport ? teleportPos.value : {}),
  maxHeight: `${panelMaxHeight.value}px`
}))

/** 视口/滚动容器变化时重新判方向（开着才需要） */
function onViewportChange(): void {
  updatePlacement()
  if (props.teleport) syncTeleportPos()
}
function bindViewportListeners(): void {
  window.addEventListener('resize', onViewportChange)
  window.addEventListener('scroll', onViewportChange, true)
}
function unbindViewportListeners(): void {
  window.removeEventListener('resize', onViewportChange)
  window.removeEventListener('scroll', onViewportChange, true)
}

function openPanel(): void {
  if (props.disabled || isOpen.value) return
  updatePlacement()
  isOpen.value = true
  resetActive()
  if (props.teleport) syncTeleportPos()
}

function onTriggerClick(): void {
  if (props.disabled) return
  if (props.teleport) {
    // teleport 模式: 打开态有全屏遮罩挡住触发钮, click 到不了这里 → 只负责"开"
    openPanel()
    return
  }
  if (isOpen.value) close()
  else openPanel()
}

/** 触发钮 keydown: 关闭态交给原生 button 语义(Enter/Space=click 打开); 打开态委托列表导航 */
function onTriggerKeydown(e: KeyboardEvent): void {
  if (!isOpen.value) return
  // Enter/Space 阻断原生 click: 确认选中后不该再触发一次 toggle
  if (e.key === 'Enter' || e.key === ' ') e.preventDefault()
  onListKeydown(e)
}

// 关闭后焦点归还触发钮: 点击选项后浮层 DOM 被移除, 焦点会掉到 body(键盘续焦需要锚点)。
// 只在焦点已丢失(body)或仍在本组件内时归还; 外点落到其他可聚焦元素的行为不被打断
// (指针序: pointerdown 触发关闭 → 微任务里 focus 归还 → 随后的 mousedown 默认聚焦仍落在点击目标)。
watch(isOpen, (open) => {
  if (open) {
    bindViewportListeners()
    return
  }
  unbindViewportListeners()
  nextTick(() => {
    const active = document.activeElement
    const inRoot = active instanceof Node && rootRef.value?.contains(active) === true
    if (!active || active === document.body || inRoot) triggerRef.value?.focus()
  })
})

onBeforeUnmount(unbindViewportListeners)

// 常规模式: 锚 = 组件根(触发钮 + 浮层); teleport 模式: 锚 = 浮层自身(根覆盖不到 body 子树)
useDismiss(
  computed(() => (props.teleport ? panelRef.value : rootRef.value)),
  isOpen,
  close
)
</script>

<template>
  <div ref="rootRef" class="relative">
    <!-- role=combobox(R2 评审): aria-activedescendant 需挂在组合部件角色上才被 AT 采纳,
         button 角色不承载该属性 —— 补 combobox 后与原生 select 的读屏暴露方式一致
         (aria-expanded/aria-haspopup="listbox"/aria-activedescendant 即 APG select-only 组合框模式) -->
    <button
      ref="triggerRef"
      type="button"
      role="combobox"
      :disabled="props.disabled"
      :aria-label="props.ariaLabel"
      aria-haspopup="listbox"
      :aria-expanded="isOpen"
      :aria-activedescendant="activeDescendant"
      :data-focusable="props.disabled ? undefined : 'true'"
        class="jc-field w-full flex items-center justify-between gap-[var(--jc-space-2)] bg-[var(--jc-field-bg)] text-primary border border-transparent rounded-[var(--jc-ctrl-radius)] outline-none focus:border-ctrl-focus focus:shadow-focus transition disabled:opacity-50 disabled:cursor-not-allowed"
      :class="sizeClass"
      @click="onTriggerClick"
      @keydown="onTriggerKeydown"
    >
      <!-- trigger 槽接管全部内容(FilmListView 图标+label+chevron 组合); 默认 = label + chevron -->
      <slot name="trigger" :selected="selected" :selected-options="selectedOptions">
        <span class="truncate" :class="{ 'text-muted': !hasSelection }">{{ triggerLabel }}</span>
        <BaseIcon name="chevron-down" size="14px" class="shrink-0 text-secondary" />
      </slot>
    </button>

    <!-- 浮层: 默认内联 absolute(按 DOM 几何寻焦, D⑧); teleport 时挂 body + fixed -->
    <Teleport to="body" :disabled="!props.teleport">
      <!-- 全屏遮罩仅 teleport 态渲染: 拦截触发钮再点的 click, 防"外点关闭→click 重开" -->
      <div v-if="isOpen && props.teleport" class="fixed inset-0 z-[var(--jc-z-overlay,900)]" data-select-backdrop aria-hidden="true" />
      <div
        v-if="isOpen"
        ref="panelRef"
        role="listbox"
        :aria-label="props.ariaLabel"
        :aria-multiselectable="props.multiple ? 'true' : undefined"
        class="overflow-auto rounded-lg border border-subtle bg-surface shadow-lg py-1"
        :class="
          props.teleport
            ? 'fixed z-[var(--jc-z-modal,1000)]'
            : ['absolute left-0 z-50 w-full', placement === 'up' ? 'bottom-full mb-1' : 'top-full mt-1']
        "
        :style="panelStyle"
        :data-placement="placement"
        @click.stop
      >
        <p
          v-if="!props.options.length"
          class="px-[var(--jc-ctrl-px)] py-[var(--jc-ctrl-py)] text-xs text-muted"
        >
          {{ props.emptyText }}
        </p>
        <!-- 双指示取舍(R2 评审, 待遥控器实测): 选项带 data-focusable(DOM 焦点可移入选项,
             键盘焦点环落在聚焦项)而键盘高亮是 activeIndex 的 bg 类 —— 指针/遥控器直选聚焦项时 Enter 走
             原生 click 确认聚焦项, 与 activeIndex 高亮可短暂分叉呈双高亮; 结果一致(确认的都是聚焦项),
             若实测分叉观感明显, 再在选项聚焦时同步 activeIndex -->
        <button
          v-for="(opt, i) in props.options"
          :key="String(opt.value)"
          :id="`jc-opt-${uid}-${i}`"
          type="button"
          role="option"
          :aria-selected="isSelected(opt)"
          :data-focusable="true"
          class="jc-select__option w-full text-left flex items-center gap-[var(--jc-space-2)] px-[var(--jc-ctrl-px)] py-[var(--jc-ctrl-py)] text-[length:var(--jc-ctrl-fs)] hover:bg-[var(--jc-bg-hover)]"
          :class="{
            'text-[var(--jc-action)]': isSelected(opt),
            'bg-[var(--jc-bg-hover)]': i === activeIndex
          }"
          @click="confirmIndex(i)"
        >
          <!-- 多选：左侧复选框只做选中态指示，整行都可点（点行 = 勾选/取消，不再只能点小方块） -->
          <span
            v-if="props.multiple"
            aria-hidden="true"
            class="jc-select__box flex h-4 w-4 shrink-0 items-center justify-center rounded-[var(--jc-radius-sm)] border transition-colors"
            :class="
              isSelected(opt) ? 'border-[var(--jc-action)] bg-[var(--jc-action)]' : 'border-ctrl bg-elevated'
            "
          >
            <svg v-if="isSelected(opt)" viewBox="0 0 12 12" class="h-2.5 w-2.5">
              <polyline
                points="2.5,6.5 5,9 9.5,3.5"
                fill="none"
                stroke="var(--jc-on-accent)"
                stroke-width="2"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
            </svg>
          </span>
          <!-- option 槽: 定制选项内容(图标等); 作用域 = option/active(键盘)/selected(选中) -->
          <slot name="option" :option="opt" :active="i === activeIndex" :selected="isSelected(opt)">
            <span class="truncate">{{ opt.label }}</span>
          </slot>
          <!-- 单选：选中项右侧打勾（Element Plus / Ant Design 的选中态做法） -->
          <svg
            v-if="!props.multiple && isSelected(opt)"
            aria-hidden="true"
            viewBox="0 0 12 12"
            class="jc-select__tick ml-auto h-3 w-3 shrink-0"
          >
            <polyline
              points="2.5,6.5 5,9 9.5,3.5"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </svg>
        </button>
      </div>
    </Teleport>
  </div>
</template>
