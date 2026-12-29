<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { Card } from '@/types/film'
import FilmCard from './FilmCard.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import SectionHeader from '@/components/base/SectionHeader.vue'
import type { RowTab } from '@/composables/useRowTabs'

interface Props {
  title?: string
  /** "更多" 链接 router-link to */
  moreLink?: { path: string; query?: Record<string, string | number> } | string
  items: Card[]
  /** key 字段名，默认 id */
  itemKey?: keyof Card
  /** 子分类 tab（2026-12-28）：空/未传 = 不显示 */
  tabs?: RowTab[]
  /** 当前选中 tab id（0 = 全部） */
  activeTab?: number
  /** tab 数据加载中 → 显示骨架卡（2026-12-28 懒加载） */
  loading?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  title: '',
  moreLink: '',
  itemKey: 'mid',
  tabs: () => [],
  activeTab: 0,
  loading: false
})

const emit = defineEmits<{ (e: 'tab-change', id: number): void }>()

/** 加载中的骨架张数 = 当前可见列数向上取整（读 --jc-rail-cols，与真实列数同阶梯） */
const skelCount = ref(7)
watch(
  () => props.loading,
  (v) => {
    if (!v) return
    const raw = getComputedStyle(document.documentElement).getPropertyValue('--jc-rail-cols')
    const n = Math.ceil(parseFloat(raw) || 7)
    skelCount.value = Math.max(1, n)
  }
)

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

/* 2026-12-29：换 tab / 换数据后行首必须归位。keyed 列表换序时 Vue 会搬动已有卡片节点,
 * Chrome 的 snap 吸附会“粘住”原先吸附的那张卡（snap target sticking），把 scrollLeft 挪到
 * 一个非整位的位置 → 首卡被裁（实测 672 / 352）。只在 key 序列变了才归零（同序静默刷新不动）。 */
watch(
  () =>
    props.loading ? 'sk' : props.items.map((it, idx) => getItemKey(it, idx)).join(','),
  () => {
    if (scrollEl.value) scrollEl.value.scrollLeft = 0
  },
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
      title-class="jc-film-row__title text-[length:var(--jc-fs-md)] md:text-[length:var(--jc-fs-lg)] font-[var(--jc-fw-bold)] text-primary leading-[var(--jc-lh-snug)]"
    >
      <template v-if="props.tabs.length > 1" #tabs>
        <div
          class="jc-film-row__tabs"
          role="tablist"
          :aria-label="title ? `${title} 子分类` : '子分类'"
        >
          <button
            v-for="t in props.tabs"
            :key="t.id"
            type="button"
            role="tab"
            class="jc-film-row__tab"
            :class="t.id === props.activeTab ? 'jc-film-row__tab--active' : ''"
            :aria-selected="t.id === props.activeTab ? 'true' : 'false'"
            data-focusable="true"
            tabindex="0"
            @click="emit('tab-change', t.id)"
          >{{ t.name }}</button>
        </div>
      </template>
    </SectionHeader>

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
        <!-- （左侧缩进已移到滚动容器自身的 margin-left：不能再当滚动内容里的占位块，见 style 注释） -->
        <!-- tab 懒加载中（2026-12-28）：同一套列宽公式下的骨架卡 -->
        <template v-if="props.loading">
          <div
            v-for="i in skelCount"
            :key="'sk' + i"
            class="jc-film-row__item shrink-0"
          >
            <BaseSkeleton shape="rect" ratio="3/4" width="100%" />
          </div>
        </template>
        <template v-else>
          <div
            v-for="(item, idx) in items"
            :key="getItemKey(item, idx)"
            class="jc-film-row__item shrink-0"
          >
            <slot name="item" :item="item" :index="idx">
              <FilmCard :item="item" :show-title-below="true" />
            </slot>
          </div>
        </template>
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

<style scoped>
/* 列数 / 缩进 / 卡间距全部取自 theme.css 的全站统一阶梯(--jc-rail-*),
   这里只引用不定义 —— 与 ContinueWatchingRow 及各网格页同阶梯(3.2 → 4.2 → 5.2 → 6),
   改列数只需改 theme.css 一处。 */

.jc-film-row__scroll {
  scroll-snap-type: x mandatory;
  /* 2026-12-29 根因修复（同 ContinueWatchingRow）：首部缩进不能在滚动内容里。
     之前用「滚动区第一个 div 宽=edge」+ scroll-padding-left=edge；但 flex 的 gap 也加在
     占位块与首卡之间（吸附点实际按 edge+gap 算），且靠 scroll-padding 算吸附点不可靠
     （实测仍会停在把首卡顶到左沿的位置）。改成滚动容器 margin-left = edge：
     首部缩进永远在滚动区外，scrollLeft=0 就是正确对齐，任何重算吸附都只会落到整位。 */
  margin-left: var(--jc-rail-edge);
  scrollbar-width: none;
  -webkit-overflow-scrolling: touch;
  gap: var(--jc-rail-gap);
  /* 关键: 横向滚动容器 overflow-x:auto 会按 CSS 规范把 overflow-y 强制计算成 auto,
     导致卡片 hover scale(1.04) 上下溢出的部分被纵向裁切(顶部被截断)。
     加 padding-block 让放大溢出的上下部分落在 padding 区(属 padding box, 不裁)。 */
  padding-block: 12px;
}
.jc-film-row__scroll::-webkit-scrollbar {
  display: none;
}

.jc-film-row__edge {
  /* 首尾缩进（web 按页面 gutter; TV 用安全区, 均由变量给出） */
  width: var(--jc-rail-edge);
}

.jc-film-row__item {
  scroll-snap-align: start;
  /* 列宽基准 = 滚动容器宽度(100%), 不用 100vw。
     公式 = (100% - 可见卡间 gap 道数 × 卡间距) / 列数
     —— 首部缩进已移到滚动容器 margin-left（不在滚动内容里），
     100% 已经是「容器宽 - edge」，不再从分子里扣 edge。

     （旧版写法的来历，仅作记录：以前首部缩进是滚动内容里的占位 div，所以当时要从
     分子里扣 1 个 edge；还曾误扣 2 个 edge 导致末尾露出比例飘，已修正。） */
  width: calc(
    (100% - var(--jc-rail-gaps) * var(--jc-rail-gap)) /
      var(--jc-rail-cols)
  );
}

.jc-film-row__mask-left {
  width: 40px;
  background-image: var(--jc-mask-row-left);
  z-index: var(--jc-z-row);
  /* 默认隐藏；仅桌面(lg)且对应方向仍可滚动时(v-show)显示，避免遮挡边缘卡片 */
  display: none;
}
.jc-film-row__mask-right {
  width: 40px;
  background-image: var(--jc-mask-row-right);
  z-index: var(--jc-z-row);
  display: none;
}
@media (min-width: 1024px) {
  .jc-film-row__mask-left,
  .jc-film-row__mask-right {
    display: block;
  }
}

.jc-film-row__arrow {
  position: absolute;
  /* top 由 JS 实测写入 --row-arrow-top(见 updateArrowTop): 滚动容器 padding-top + 列宽×2/3。
     不用 CSS 公式 —— top 的百分比按容器"高"解析, 且断点规则曾被 base 覆盖导致位置错误。 */
  top: var(--row-arrow-top, 50%);
  transform: translateY(-50%);
  height: 44px;
  width: 44px;
  display: none;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 9999px;
  background-color: var(--jc-scrim);
  color: var(--jc-text-primary);
  cursor: pointer;
  z-index: calc(var(--jc-z-row) + 1);
  opacity: 0;
  transition:
    opacity var(--jc-dur-fast) var(--jc-ease-standard),
    background-color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-film-row__arrow:hover {
  background-color: var(--jc-scrim-strong);
}
.jc-film-row__arrow--left {
  left: 8px;
}
.jc-film-row__arrow--right {
  right: 8px;
}

@media (hover: hover) and (min-width: 1024px) {
  .jc-film-row__arrow {
    display: inline-flex;
  }
  .jc-film-row__viewport:hover .jc-film-row__arrow,
  .jc-film-row__viewport:focus-within .jc-film-row__arrow {
    opacity: 1;
  }
}

/* 行内子分类 tab（2026-12-28）：紧贴标题右侧，前面一条竖线分隔；
   窄屏横向可滚（不换行），当前项 primary 加粗，其余 secondary。 */
.jc-film-row__tabs {
  display: flex;
  align-items: center;
  gap: var(--jc-space-4);
  min-width: 0;
  padding-left: var(--jc-space-4);
  border-left: 1px solid var(--jc-border-default);
  overflow-x: auto;
  scrollbar-width: none;
  white-space: nowrap;
  /* 2026-12-28 用户：移动端不显示 tab（判据复用现有 768 断点，不新增） */
}
@media (max-width: 767px) {
  .jc-film-row__tabs {
    display: none;
  }
}
.jc-film-row__tabs::-webkit-scrollbar {
  display: none;
}
.jc-film-row__tab {
  padding: 0;
  border: none;
  background: transparent;
  font-size: var(--jc-fs-sm);
  line-height: var(--jc-lh-snug);
  color: var(--jc-text-secondary);
  cursor: pointer;
  white-space: nowrap;
  transition: color var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-film-row__tab:hover {
  color: var(--jc-text-primary);
}
.jc-film-row__tab--active {
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-semibold);
}
.jc-film-row__tab:focus-visible {
  outline: none;
  box-shadow: var(--jc-shadow-focus-ring);
  border-radius: var(--jc-radius-sm);
}
</style>
