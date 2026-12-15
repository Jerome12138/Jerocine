<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { Card } from '@/types/film'
import FilmCard from './FilmCard.vue'
import SectionHeader from '@/components/base/SectionHeader.vue'

interface Props {
  title?: string
  /** "更多" 链接 router-link to */
  moreLink?: { path: string; query?: Record<string, string | number> } | string
  items: Card[]
  /** key 字段名，默认 id */
  itemKey?: keyof Card
}

const props = withDefaults(defineProps<Props>(), {
  title: '',
  moreLink: '',
  itemKey: 'mid'
})

const scrollEl = ref<HTMLElement | null>(null)
const viewportEl = ref<HTMLElement | null>(null)
const canScrollLeft = ref(false)
const canScrollRight = ref(false)

function updateArrows(): void {
  const el = scrollEl.value
  if (!el) return
  updateArrowTop()
  const left = el.scrollLeft
  const max = el.scrollWidth - el.clientWidth
  // Math.round 消除亚像素: 否则最右时 left 可能永远差零点几px < max-4, 右箭头不消失
  canScrollLeft.value = Math.round(left) > 1
  canScrollRight.value = Math.round(left) < Math.round(max) - 1
}

/**
 * 箭头对准海报图片竖直中心(非"海报+下方标题"整卡中心)。
 * 用 JS 实测: top = 滚动容器 padding-top + 列宽×2/3(海报 3:4 → 高=列宽×4/3)。
 * 不用 CSS 公式的原因: ① top 的百分比按容器"高度"解析, 列宽里的 % 会算错;
 * ② 此前各断点 top 规则写在 base 规则之前被覆盖, 桌面实际套用了移动端公式(越宽偏越多)。
 * 实测自动覆盖各端(12px pad)与全部断点, 改列宽无需同步这里。
 */
function updateArrowTop(): void {
  const vp = viewportEl.value
  const el = scrollEl.value
  if (!vp || !el) return
  const item = el.querySelector<HTMLElement>('.jc-film-row__item')
  if (!item) return
  const padTop = parseFloat(getComputedStyle(el).paddingTop) || 0
  vp.style.setProperty('--row-arrow-top', `${(padTop + (item.offsetWidth * 2) / 3).toFixed(1)}px`)
}

function scrollByDir(dir: 1 | -1): void {
  const el = scrollEl.value
  if (!el) return
  const delta = el.clientWidth * 0.8 * dir
  el.scrollBy({ left: delta, behavior: 'smooth' })
}

let resizeObserver: ResizeObserver | null = null

/** 键盘焦点：把获得焦点的子项滚到视口居中（仅在 row 内部） */
function onFocusIn(e: FocusEvent): void {
  const target = e.target as HTMLElement | null
  if (!target) return
  // 只在 row 内部 scroll 容器内的目标才接管
  const scroll = scrollEl.value
  if (!scroll || !scroll.contains(target)) return
  // 只对 focusable 子项生效，避免每个内部按钮都触发
  const focusable = target.closest<HTMLElement>('[data-focusable="true"]')
  if (!focusable) return
  // 行内居中滚动（不影响竖向）
  try {
    focusable.scrollIntoView({ inline: 'center', block: 'nearest', behavior: 'smooth' })
  } catch {
    /* ignore */
  }
}

onMounted(() => {
  nextTick(updateArrows)
  scrollEl.value?.addEventListener('scroll', updateArrows, { passive: true })
  scrollEl.value?.addEventListener('focusin', onFocusIn)
  if (typeof ResizeObserver !== 'undefined' && scrollEl.value) {
    resizeObserver = new ResizeObserver(updateArrows)
    resizeObserver.observe(scrollEl.value)
  }
})
onBeforeUnmount(() => {
  scrollEl.value?.removeEventListener('scroll', updateArrows)
  scrollEl.value?.removeEventListener('focusin', onFocusIn)
  resizeObserver?.disconnect()
  resizeObserver = null
})

// 数据异步加载/变化后(首页/分类页 items 来自 API), 重算边界, 否则 canScrollLeft/Right
// 停留在初始 false, 箭头不显示或边界状态不准。
watch(
  () => props.items,
  () => nextTick(updateArrows),
  { flush: 'post' }
)

const moreTo = computed(() => {
  if (!props.moreLink) return null
  return typeof props.moreLink === 'string'
    ? { path: props.moreLink }
    : props.moreLink
})

function getItemKey(item: Card, idx: number): string | number {
  const k = props.itemKey
  const v = item[k as keyof Card]
  if (typeof v === 'string' || typeof v === 'number') return v
  return idx
}
</script>

<template>
  <section class="jc-film-row">
    <!-- 区块标题(W1e): header/h2 类经 props 整组传入逐字保留 -->
    <SectionHeader
      v-if="title || moreTo"
      :title="title"
      :more-to="moreTo"
      header-class="container-page flex items-end justify-between gap-[var(--jc-space-4)] mb-[var(--jc-space-3)]"
      title-class="jc-film-row__title text-[length:var(--jc-fs-lg)] font-[var(--jc-fw-bold)] text-primary leading-[var(--jc-lh-snug)]"
    />

    <div
      ref="viewportEl"
      class="jc-film-row__viewport relative group"
    >
      <!-- 左右遮罩（桌面）：跟随滚动边界显隐，避免常驻遮挡边缘卡片与标题 -->
      <div v-show="canScrollLeft" class="jc-film-row__mask-left absolute inset-y-0 left-0 pointer-events-none" />
      <div v-show="canScrollRight" class="jc-film-row__mask-right absolute inset-y-0 right-0 pointer-events-none" />

      <!-- 横向滚动容器 -->
      <div
        ref="scrollEl"
        class="jc-film-row__scroll flex overflow-x-auto scroll-smooth"
        data-focus-zone="rail"
      >
        <!-- 左侧缩进（与页面 gutter 对齐） -->
        <div class="jc-film-row__edge shrink-0" aria-hidden="true" />
        <div
          v-for="(item, idx) in items"
          :key="getItemKey(item, idx)"
          class="jc-film-row__item shrink-0"
        >
          <slot name="item" :item="item" :index="idx">
            <FilmCard :item="item" :show-title-below="true" />
          </slot>
        </div>
        <div class="jc-film-row__edge shrink-0" aria-hidden="true" />
      </div>

      <!-- 左箭头 -->
      <button
        v-show="canScrollLeft"
        class="jc-film-row__arrow jc-film-row__arrow--left"
        data-focusable="true"
        tabindex="0"
        aria-label="scroll left"
        @click="scrollByDir(-1)"
      >
        <BaseIcon name="chevron-left" size="24px" />
      </button>
      <button
        v-show="canScrollRight"
        class="jc-film-row__arrow jc-film-row__arrow--right"
        data-focusable="true"
        tabindex="0"
        aria-label="scroll right"
        @click="scrollByDir(1)"
      >
        <BaseIcon name="chevron-right" size="24px" />
      </button>
    </div>
  </section>
</template>
