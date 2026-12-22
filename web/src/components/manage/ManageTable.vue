<script setup lang="ts" generic="T extends Record<string, any>">
import { computed, ref, useSlots, type VNodeChild } from 'vue'
import { useEventListener } from '@vueuse/core'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BasePagination from '@/components/base/BasePagination.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import ManageCheckbox from '@/components/manage/ManageCheckbox.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageSheet from '@/components/manage/ManageSheet.vue'
import { useViewMode } from '@/composables/useViewMode'

export interface ColumnFilterOption {
  label: string
  value: string | number
}

export interface ColumnFilter {
  options: ColumnFilterOption[]
  /** 受控值; undefined = 未筛选; multiple 时为数组 */
  value?: string | number | Array<string | number>
  /** 多选, 默认 false (单选) */
  multiple?: boolean
}

export interface Column<U> {
  /** 列标识 (v-for key 与事件 key); 允许派生列名, 不再限定 keyof U */
  key: string
  /** 取值字段; 省略时回落 key (旧用法 `key: 'name' as const` 继续成立) */
  field?: keyof U & string
  label: string
  width?: string
  align?: 'left' | 'center' | 'right'
  /** 受控排序开关 (无 sorter 时仅 emit) */
  sortable?: boolean
  /** 客户端排序回调; 提供后点击表头自动排序 (非受控) */
  sorter?: (a: U, b: U) => number
  /** 表头筛选配置 (漏斗按钮 + 内联面板, 全受控) */
  filter?: ColumnFilter
  /** 列内联渲染; 优先级 render > #cell 插槽 > 默认文本 */
  render?: (row: U) => VNodeChild
}

/**
 * #cell 插槽收到的列类型: key 仍限定 keyof U & string (签名不变的旧契约),
 * 页面 `row[col.key]` 的既有写法继续类型安全; 派生列放宽只发生在 props 输入侧。
 */
export type TableCellCol<U> = Column<U> & { key: keyof U & string }

export interface ManageTableProps<U extends Record<string, any>> {
  columns: Column<U>[]
  rows: U[]
  rowKey: keyof U & string
  loading?: boolean
  empty?: string
  mobileVariant?: 'card' | 'scroll'
  /** 操作列宽度 (桌面端 th 列宽), 默认 180px */
  actionsWidth?: string
  /** 服务端总数; 传了且 >0 才渲染内置分页条 */
  total?: number
  /** 受控页码 (配 v-model:current 使用) */
  current?: number
  /** 页大小, 默认 20 */
  pageSize?: number
  /** 透传 BasePagination 的桌面页码数, 默认 7 */
  pagerCount?: number
  /** 分页条左端「共 N {totalUnit}」的量词, 默认 条 */
  totalUnit?: string
  /** 可选每页条数（>1 项时分页条左端出现「N / 页」下拉；选中 emit update:pageSize） */
  pageSizes?: number[]
  /** 操作列固定到右侧（横向滚动时不跟着走） */
  stickyActions?: boolean
  /** 桌面高度自适应, 默认 true; mobile card 模式忽略 */
  fit?: boolean
  /** fit 模式滚动区最低高度, 默认 '320px' */
  minHeight?: string
  /** 受控排序箭头显示 (无 sorter 的 sortable 列用) */
  sortState?: { key: string; order: 'asc' | 'desc' }
  /** 行选择：最左加勾选列（受控 selectedKeys）；表头勾选 = 当前 rows 全选/全不选 */
  selectable?: boolean
  /** 已选行 rowKey 列表（配 v-model:selected-keys / @update:selectedKeys） */
  selectedKeys?: Array<string | number>
  /** 行展开：最左加展开箭头列，展开内容走 #expand 插槽（受控 expandedKeys） */
  expandable?: boolean
  /** 已展开行 rowKey 列表 */
  expandedKeys?: Array<string | number>
  /** 手机档（卡片态）把 #toolbar 收进「筛选」抽屉（设计稿：筛选项收进筛选抽屉） */
  mobileFilterDrawer?: boolean
  /** 追加下一页中（usePagedList.loadingMore）：下滑加载期间防重复触发 + 按钮 loading */
  loadingMore?: boolean
}

const props = withDefaults(defineProps<ManageTableProps<T>>(), {
  mobileVariant: 'card',
  actionsWidth: '180px',
  stickyActions: false,
  pageSize: 20,
  pagerCount: 7,
  totalUnit: '条',
  fit: true,
  minHeight: '320px',
  selectable: false,
  expandable: false,
  mobileFilterDrawer: false,
  loadingMore: false,
  selectedKeys: () => [],
  expandedKeys: () => []
})

const emit = defineEmits<{
  (e: 'update:current', page: number): void
  (e: 'update:pageSize', size: number): void
  (e: 'page-change', page: number): void
  (e: 'sort-change', s: { key: string; order: 'asc' | 'desc' | null }): void
  (e: 'filter-change', f: { key: string; value: string | number | Array<string | number> | undefined }): void
  (e: 'update:selectedKeys', keys: Array<string | number>): void
  (e: 'update:expandedKeys', keys: Array<string | number>): void
  /** 移动端卡片态「加载更多」：宿主把下一页追加进 rows（如 usePagedList.loadMore） */
  (e: 'load-more'): void
}>()

/** 手机档筛选抽屉开关（mobileFilterDrawer 时用） */
const filterSheetOpen = ref(false)

/** 卡片态列表滚动容器：滚近底部自动触发 load-more（移动端下滑加载，2026-12-19） */
const cardListRef = ref<HTMLElement | null>(null)
function onCardListScroll(e: Event): void {
  const el = e.target as HTMLElement | null
  if (!el) return
  const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 120
  if (nearBottom && remaining.value > 0 && !props.loadingMore) emit('load-more')
}

/** 移动端「加载更多」还剩多少条（total - 已加载到的 current*pageSize） */
const remaining = computed(() =>
  Math.max(0, (props.total ?? 0) - (props.current ?? 1) * Math.max(1, props.pageSize ?? 20))
)

// ---- 行选择（受控）: 表格只 emit 新的 keys 列表, 是否「全选」由父级 v-model 接走 ----
const selectedSet = computed<Set<string | number>>(() => new Set(props.selectedKeys ?? []))
function rowKeyOf(row: T): string | number {
  return row[props.rowKey] as string | number
}
function isSelected(row: T): boolean {
  return selectedSet.value.has(rowKeyOf(row))
}
function toggleSelect(row: T): void {
  const k = rowKeyOf(row)
  const next = new Set(selectedSet.value)
  if (next.has(k)) next.delete(k)
  else next.add(k)
  emit('update:selectedKeys', [...next])
}
const allSelected = computed(() => props.rows.length > 0 && props.rows.every((r) => isSelected(r)))
const someSelected = computed(() => !allSelected.value && props.rows.some((r) => isSelected(r)))
function toggleSelectAll(): void {
  if (allSelected.value) {
    // 取消当前 rows 里的全部勾选（保留其他页已选的 key）
    const drop = new Set(props.rows.map(rowKeyOf))
    emit('update:selectedKeys', [...selectedSet.value].filter((k) => !drop.has(k)))
  } else {
    const next = new Set(selectedSet.value)
    props.rows.forEach((r) => next.add(rowKeyOf(r)))
    emit('update:selectedKeys', [...next])
  }
}

// ---- 行展开（受控） ----
const expandedSet = computed<Set<string | number>>(() => new Set(props.expandedKeys ?? []))
function isExpanded(row: T): boolean {
  return expandedSet.value.has(rowKeyOf(row))
}
function toggleExpand(row: T): void {
  const k = rowKeyOf(row)
  const next = new Set(expandedSet.value)
  if (next.has(k)) next.delete(k)
  else next.add(k)
  emit('update:expandedKeys', [...next])
}

/** 桌面表格列数（含选择/展开列与操作列）—— 展开行 td 的 colspan 用 */
const slots = useSlots()
const colSpan = computed(
  () => props.columns.length + (props.selectable || props.expandable ? 1 : 0) + (slots.actions ? 1 : 0)
)

/** 内置分页条渲染条件: total 显式传入且 > 0 */
const showPagination = computed(() => props.total !== undefined && props.total > 0)

function onPagerChange(page: number): void {
  // page-change 语义同 BasePagination.change (用户点击); 越界钳制只走 update:current
  emit('page-change', page)
}

function onPagerCurrentUpdate(page: number): void {
  emit('update:current', page)
}

function onPagerPageSize(size: number): void {
  emit('update:pageSize', size)
}

defineSlots<{
  cell(props: { row: T; col: TableCellCol<T>; value: unknown }): unknown
  actions(props: { row: T }): unknown
  toolbar(): unknown
  'mobile-toolbar'(): unknown
  'mobile-card'(props: { row: T; index: number }): unknown
  expand(props: { row: T }): unknown
}>()

const { isMobile } = useViewMode()
const useCardMode = computed(() => isMobile.value && props.mobileVariant === 'card')

/** fit 只作用于桌面表格形态; mobile card 模式忽略 (卡片流天然不限高) */
const isFit = computed(() => props.fit && !useCardMode.value)

/** 列取值 helper: field 优先, 回落 key; 桌面与卡片分支共享 */
function cellValue(row: T, col: Column<T>): unknown {
  return row[(col.field ?? col.key) as keyof T]
}

/**
 * render 列的渲染载体: 函数式组件, 直接返回 col.render(row) 的 vnode。
 * (模板插值无法渲染 vnode, 经此转发; 桌面 td 与卡片分支共用。)
 */
function CellRender(p: { row: T; col: Column<T> }): VNodeChild {
  return p.col.render!(p.row)
}

// ---- 表头排序 ----
// sorter 列: 非受控, 内部状态驱动箭头 + computed 排序输出 (不改 props.rows);
// sortable 无 sorter 列: 点击仅 emit, 箭头由 props.sortState 受控显示。
const sortKey = ref<string | null>(null)
const sortOrder = ref<'asc' | 'desc' | null>(null)

function canSort(col: Column<T>): boolean {
  return typeof col.sorter === 'function' || col.sortable === true
}

function sortArrow(col: Column<T>): 'asc' | 'desc' | null {
  if (typeof col.sorter === 'function') {
    return sortKey.value === col.key ? sortOrder.value : null
  }
  if (props.sortState && props.sortState.key === col.key) {
    return props.sortState.order
  }
  return null
}

function onSortClick(col: Column<T>): void {
  let next: 'asc' | 'desc' | null
  if (sortKey.value !== col.key || !sortOrder.value) {
    next = 'asc'
  } else if (sortOrder.value === 'asc') {
    next = 'desc'
  } else {
    next = null
  }
  sortKey.value = next ? col.key : null
  sortOrder.value = next
  emit('sort-change', { key: col.key, order: next })
}

/** 桌面表格实际渲染行: 内部排序命中时输出副本, 否则原样返回 */
const displayRows = computed<T[]>(() => {
  const key = sortKey.value
  const order = sortOrder.value
  if (!key || !order) return props.rows
  const col = props.columns.find(c => c.key === key)
  if (!col || typeof col.sorter !== 'function') return props.rows
  const sorted = [...props.rows].sort(col.sorter)
  return order === 'desc' ? sorted.reverse() : sorted
})

// ---- 表头筛选 (全受控: 高亮/勾选态来自 col.filter.value, 组件只 emit) ----
const openFilterKey = ref<string | null>(null)
const filterWraps = new Map<string, HTMLElement>()

function setFilterWrap(key: string, el: unknown): void {
  const node = el as HTMLElement | null
  if (node) {
    filterWraps.set(key, node)
  } else {
    filterWraps.delete(key)
  }
}

function toggleFilter(col: Column<T>): void {
  openFilterKey.value = openFilterKey.value === col.key ? null : col.key
}

function closeFilter(): void {
  openFilterKey.value = null
}

// 面板关闭三通道: ESC / 点面板外 / 再点漏斗。漏斗在面板包裹层内, 不被外点误判。
useEventListener(document, 'keydown', (e: KeyboardEvent) => {
  if (e.key === 'Escape') closeFilter()
})

function onDocPointerDown(e: Event): void {
  const key = openFilterKey.value
  if (!key) return
  const wrap = filterWraps.get(key)
  const target = e.target as Node | null
  if (wrap && target && !wrap.contains(target)) closeFilter()
}
useEventListener(document, 'pointerdown', onDocPointerDown)
useEventListener(document, 'mousedown', onDocPointerDown)

function filterActiveValues(f: ColumnFilter): Array<string | number> {
  if (f.value === undefined) return []
  return Array.isArray(f.value) ? f.value : [f.value]
}

function isFilterActive(col: Column<T>): boolean {
  const f = col.filter
  if (!f || f.value === undefined) return false
  return Array.isArray(f.value) ? f.value.length > 0 : true
}

function isOptionHit(f: ColumnFilter, option: ColumnFilterOption): boolean {
  if (f.multiple) return filterActiveValues(f).some(v => v === option.value)
  return f.value === option.value
}

function onFilterOptionClick(col: Column<T>, option: ColumnFilterOption): void {
  const f = col.filter
  if (!f) return
  if (f.multiple) {
    const cur = filterActiveValues(f)
    const has = cur.some(v => v === option.value)
    const next = has ? cur.filter(v => v !== option.value) : [...cur, option.value]
    emit('filter-change', { key: col.key, value: next.length > 0 ? next : undefined })
  } else {
    const cleared = f.value === option.value
    emit('filter-change', { key: col.key, value: cleared ? undefined : option.value })
  }
}
</script>

<template>
  <section
    class="jc-table bg-surface rounded-card shadow-card overflow-hidden"
    :class="{ 'jc-table--fit': isFit, 'flex min-h-0 flex-1 flex-col': useCardMode }"
  >
    <header
      v-if="$slots.toolbar && !(useCardMode && props.mobileFilterDrawer)"
      class="px-[var(--jc-space-5)] py-[var(--jc-space-4)] border-b border-subtle flex flex-wrap gap-[var(--jc-space-3)] items-center justify-between"
    >
      <slot name="toolbar" />
    </header>

    <!-- 手机档顶部条：常驻 #mobile-toolbar（常用搜索/筛选/按钮留顶部）+「筛选」入口（其余收进抽屉） -->
    <div
      v-if="useCardMode && ($slots['mobile-toolbar'] || (props.mobileFilterDrawer && $slots.toolbar))"
      class="flex items-start gap-[var(--jc-space-2)] px-[var(--jc-space-4)] pt-[var(--jc-space-3)]"
    >
      <div v-if="$slots['mobile-toolbar']" class="flex-1 min-w-0">
        <slot name="mobile-toolbar" />
      </div>
      <span v-else class="flex-1" />
      <ManageButton
        v-if="props.mobileFilterDrawer && $slots.toolbar"
        size="sm"
        variant="outline"
        class="shrink-0"
        @click="filterSheetOpen = true"
      >筛选</ManageButton>
    </div>

    <div v-if="props.loading" class="p-[var(--jc-space-5)] flex flex-col gap-[var(--jc-space-3)]">
      <BaseSkeleton v-for="i in 5" :key="i" shape="rect" :height="'40px'" />
    </div>

    <div v-else-if="props.rows.length === 0" class="px-[var(--jc-space-4)] py-[var(--jc-space-4)]">
      <BaseEmpty variant="panel" :description="props.empty || '暂无数据'" />
    </div>

    <div
      v-else-if="useCardMode"
      ref="cardListRef"
      class="jc-card-list jc-scrollauto jc-scroll-y block min-h-0 flex-1 space-y-[var(--jc-space-3)] overflow-y-auto p-[var(--jc-space-3)]"
      @scroll="onCardListScroll"
    >
      <article
        v-for="(row, idx) in props.rows"
        :key="String(row[props.rowKey])"
        class="bg-elevated rounded-[var(--jc-radius-md)] border border-default p-[var(--jc-space-4)] min-h-[44px]"
      >
        <slot name="mobile-card" :row="row" :index="idx">
          <div v-if="props.selectable || props.expandable" class="flex items-center gap-[var(--jc-space-2)] mb-[var(--jc-space-2)]">
            <ManageCheckbox
              v-if="props.selectable"
              :model-value="isSelected(row)"
              @update:model-value="toggleSelect(row)"
            >
              <span class="sr-only">选择本行</span>
            </ManageCheckbox>
            <button
              v-if="props.expandable"
              type="button"
              class="jc-table__expander inline-flex items-center justify-center w-6 h-6 rounded-[var(--jc-radius-sm)] text-muted"
              :aria-expanded="isExpanded(row)"
              :aria-label="isExpanded(row) ? '收起' : '展开'"
              @click="toggleExpand(row)"
            >
              <span class="jc-table__expander-icon" :class="{ 'jc-table__expander-icon--open': isExpanded(row) }">▸</span>
            </button>
          </div>
          <header class="font-[var(--jc-fw-semibold)] text-primary mb-[var(--jc-space-2)]">
            <CellRender v-if="props.columns[0]?.render" :row="row" :col="props.columns[0]!" />
            <slot
              v-else
              name="cell"
              :row="row"
              :col="props.columns[0] as TableCellCol<T>"
              :value="cellValue(row, props.columns[0]!)"
            >
              {{ cellValue(row, props.columns[0]!) ?? '—' }}
            </slot>
          </header>
          <dl class="text-sm text-secondary space-y-[var(--jc-space-1)]">
            <div
              v-for="col in props.columns.slice(1)"
              :key="col.key"
              class="flex gap-[var(--jc-space-2)]"
            >
              <dt class="text-muted shrink-0">{{ col.label }}:</dt>
              <dd class="min-w-0 break-words">
                <CellRender v-if="col.render" :row="row" :col="col" />
                <slot v-else name="cell" :row="row" :col="col as TableCellCol<T>" :value="cellValue(row, col)">
                  {{ cellValue(row, col) ?? '—' }}
                </slot>
              </dd>
            </div>
          </dl>
          <div
            v-if="$slots.actions"
            class="mt-[var(--jc-space-3)] pt-[var(--jc-space-3)] border-t border-subtle flex gap-[var(--jc-space-2)] justify-end flex-wrap"
          >
            <slot name="actions" :row="row" />
          </div>
          <div
            v-if="props.expandable && isExpanded(row) && $slots.expand"
            class="mt-[var(--jc-space-3)] pt-[var(--jc-space-3)] border-t border-subtle"
          >
            <slot name="expand" :row="row" />
          </div>
        </slot>
      </article>
    </div>

    <div
      v-else
      :class="isFit ? 'jc-table__scroll' : 'overflow-x-auto'"
      :style="isFit ? { minHeight: props.minHeight } : undefined"
    >
      <table class="min-w-full text-sm">
        <thead>
          <tr class="border-b border-subtle text-secondary">
            <!-- 选择列 / 展开列（最左）：表头勾选 = 当前页全选/全不选 -->
            <th
              v-if="props.selectable || props.expandable"
              class="jc-table__th px-[var(--jc-space-3)]"
              style="width: 1%"
            >
              <ManageCheckbox
                v-if="props.selectable"
                :model-value="allSelected"
                :indeterminate="someSelected"
                @update:model-value="toggleSelectAll"
              >
                <span class="sr-only">全选当前页</span>
              </ManageCheckbox>
            </th>
            <th
              v-for="col in props.columns"
              :key="col.key"
              :style="col.width ? { width: col.width } : undefined"
              class="jc-table__th text-left font-[var(--jc-fw-semibold)] px-[var(--jc-space-4)]"
              :class="{
                'text-right': col.align === 'right',
                'text-center': col.align === 'center'
              }"
            >
              <div
                class="flex items-center gap-[var(--jc-space-1)]"
                :class="col.align === 'right' ? 'justify-end' : col.align === 'center' ? 'justify-center' : ''"
              >
                <button
                  v-if="canSort(col)"
                  type="button"
                  class="jc-hotarea jc-th-sort inline-flex items-center gap-[2px] hover:text-primary transition-colors"
                  style="--jc-hotarea-inset: 4px"
                  data-focusable="true"
                  @click="onSortClick(col)"
                >
                  <span>{{ col.label }}</span>
                  <span
                    v-if="sortArrow(col)"
                    class="jc-th-sort__arrow text-[10px] leading-none"
                    aria-hidden="true"
                    >{{ sortArrow(col) === 'asc' ? '▲' : '▼' }}</span
                  >
                </button>
                <span v-else>{{ col.label }}</span>
                <div
                  v-if="col.filter"
                  class="relative inline-flex"
                  :ref="el => setFilterWrap(col.key, el)"
                >
                  <button
                    type="button"
                    class="jc-hotarea jc-th-filter inline-flex items-center justify-center w-[var(--jc-ctrl-h)] h-[var(--jc-ctrl-h)] rounded-[var(--jc-radius-sm)] transition-colors"
                    style="--jc-hotarea-inset: 4px"
                    :class="
                      isFilterActive(col)
                        ? 'jc-th-filter--active text-[var(--jc-action)]'
                        : 'text-muted hover:text-secondary'
                    "
                    data-focusable="true"
                    :aria-label="`筛选 ${col.label}`"
                    :aria-expanded="openFilterKey === col.key"
                    @click="toggleFilter(col)"
                  >
                    <svg
                      viewBox="0 0 24 24"
                      width="14"
                      height="14"
                      fill="none"
                      stroke="currentColor"
                      stroke-width="2"
                      stroke-linecap="round"
                      stroke-linejoin="round"
                      aria-hidden="true"
                    >
                      <polygon points="22 3 2 3 10 12.46 10 19 14 21 14 12.46 22 3" />
                    </svg>
                  </button>
                  <div
                    v-if="openFilterKey === col.key"
                    class="jc-th-filter__panel absolute left-0 top-full z-20 mt-[var(--jc-space-1)] min-w-[140px] rounded-[var(--jc-radius-md)] border border-subtle bg-surface p-[var(--jc-space-2)] shadow-card"
                  >
                    <template v-if="col.filter.multiple">
                      <!-- ManageCheckbox 统一勾选框: 原裸 input 的悬空 token(--jc-brand)随之消灭;
                           选项行样式经 attrs 透传到组件根 label -->
                      <ManageCheckbox
                        v-for="opt in col.filter.options"
                        :key="String(opt.value)"
                        class="w-full rounded-[var(--jc-radius-sm)] px-[var(--jc-space-2)] py-[var(--jc-space-1)] hover:bg-[var(--jc-on-media-hover)]"
                        :model-value="isOptionHit(col.filter, opt)"
                        @update:model-value="onFilterOptionClick(col, opt)"
                      >
                        <span class="text-sm">{{ opt.label }}</span>
                      </ManageCheckbox>
                    </template>
                    <template v-else>
                      <button
                        v-for="opt in col.filter.options"
                        :key="String(opt.value)"
                        type="button"
                        class="block w-full text-left rounded-[var(--jc-radius-sm)] px-[var(--jc-space-2)] py-[var(--jc-space-1)] text-sm transition-colors"
                        :class="
                          isOptionHit(col.filter, opt)
                            ? 'jc-th-filter__option-btn--active bg-[var(--jc-on-media-hover)] text-primary'
                            : 'text-secondary hover:bg-[var(--jc-on-media-hover)]'
                        "
                        data-focusable="true"
                        @click="onFilterOptionClick(col, opt)"
                      >
                        {{ opt.label }}
                      </button>
                    </template>
                  </div>
                </div>
              </div>
            </th>
            <th
              v-if="$slots.actions"
              :style="{ width: props.actionsWidth }"
              class="jc-table__th text-right font-[var(--jc-fw-semibold)] px-[var(--jc-space-4)]"
              :class="props.stickyActions ? 'sticky right-0 z-[2] bg-surface shadow-[-6px_0_8px_-6px_var(--jc-shadow-tint)]' : ''"
            >
              操作
            </th>
          </tr>
        </thead>
        <tbody>
          <template v-for="row in displayRows" :key="String(row[props.rowKey])">
          <tr
            class="jc-table__row group border-b border-subtle hover:bg-[var(--jc-bg-hover)] transition-colors"
            :class="{ 'jc-table__row--selected': props.selectable && isSelected(row) }"
          >
            <!-- 选择 / 展开列 -->
            <td
              v-if="props.selectable || props.expandable"
              class="jc-table__td px-[var(--jc-space-3)]"
            >
              <div class="flex items-center gap-[var(--jc-space-1)]">
                <button
                  v-if="props.expandable"
                  type="button"
                  class="jc-table__expander inline-flex items-center justify-center w-6 h-6 rounded-[var(--jc-radius-sm)] text-muted hover:text-primary hover:bg-[var(--jc-bg-hover)] transition-colors"
                  :aria-expanded="isExpanded(row)"
                  :aria-label="isExpanded(row) ? '收起' : '展开'"
                  data-focusable="true"
                  @click="toggleExpand(row)"
                >
                  <span class="jc-table__expander-icon" :class="{ 'jc-table__expander-icon--open': isExpanded(row) }">▸</span>
                </button>
                <ManageCheckbox
                  v-if="props.selectable"
                  :model-value="isSelected(row)"
                  @update:model-value="toggleSelect(row)"
                >
                  <span class="sr-only">选择本行</span>
                </ManageCheckbox>
              </div>
            </td>
            <td
              v-for="col in props.columns"
              :key="col.key"
              class="jc-table__td px-[var(--jc-space-4)] text-primary"
              :class="{
                'text-right': col.align === 'right',
                'text-center': col.align === 'center'
              }"
            >
              <CellRender v-if="col.render" :row="row" :col="col" />
              <slot v-else name="cell" :row="row" :col="col as TableCellCol<T>" :value="cellValue(row, col)">
                {{ cellValue(row, col) ?? '—' }}
              </slot>
            </td>
            <td
              v-if="$slots.actions"
              class="jc-table__td px-[var(--jc-space-4)] text-right"
              :class="
                props.stickyActions
                  ? 'sticky right-0 z-[1] bg-surface transition-colors group-hover:bg-[var(--jc-bg-hover)]'
                  : ''
              "
            >
              <slot name="actions" :row="row" />
            </td>
          </tr>
          <!-- 展开行（受控 expandedKeys）: 整行 td，内容由 #expand 插槽提供 -->
          <tr v-if="props.expandable && isExpanded(row)" class="jc-table__expand-row">
            <td :colspan="colSpan" class="jc-table__td px-[var(--jc-space-4)] bg-[var(--jc-bg-inset)]">
              <slot name="expand" :row="row" />
            </td>
          </tr>
          </template>
        </tbody>
      </table>
    </div>

    <!-- 内置分页条: total 显式传入且 > 0 才渲染; 组件不持有页码状态 (受控) -->
    <footer
      v-if="showPagination"
      class="jc-table__pagination shrink-0 border-t border-subtle px-[14px] py-[var(--jc-space-3)]"
    >
      <!-- 移动端卡片态：分页变「加载更多」（设计稿：手机档位分页变加载更多） -->
      <div
        v-if="useCardMode"
        class="flex items-center justify-between gap-[var(--jc-space-2)]"
      >
        <span class="text-[length:var(--jc-fs-caption)] text-muted">
          共 {{ props.total }} {{ props.totalUnit }} · 已加载 {{ props.rows.length }}
        </span>
        <ManageButton
          v-if="remaining > 0"
          variant="outline"
          size="sm"
          :loading="props.loadingMore"
          @click="emit('load-more')"
        >加载更多（还剩 {{ remaining }} {{ props.totalUnit }}）</ManageButton>
        <span v-else class="text-[length:var(--jc-fs-caption)] text-muted">已全部加载</span>
      </div>
      <BasePagination
        v-else
        :current="props.current ?? 1"
        :page-size="props.pageSize"
        :total="props.total ?? 0"
        :pager-count="props.pagerCount"
        show-total
        :unit="props.totalUnit"
        :page-sizes="props.pageSizes"
        @change="onPagerChange"
        @update:current="onPagerCurrentUpdate"
        @update:page-size="onPagerPageSize"
      />
    </footer>

    <!-- 手机档筛选抽屉：内容 = 同一份 #toolbar 插槽 -->
    <ManageSheet v-if="props.mobileFilterDrawer" v-model="filterSheetOpen" title="筛选" width="420px">
      <div class="flex flex-col gap-[var(--jc-space-3)]">
        <slot name="toolbar" />
      </div>
      <template #footer>
        <ManageButton @click="filterSheetOpen = false">完成</ManageButton>
      </template>
    </ManageSheet>
  </section>
</template>

<style scoped>
/* fit 高度链: 根纵排 + 滚动区吃满剩余空间 (ManageLayout 的 .jc-manage-main 提供外层高度) */
.jc-table--fit {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.jc-table__scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

/* 表格紧凑密度: 单元格纵向 padding 走令牌 (theme.css 定义 --jc-table-cell-py, 缺省 10px) */
.jc-table__th,
.jc-table__td {
  padding-top: var(--jc-table-cell-py, 10px);
  padding-bottom: var(--jc-table-cell-py, 10px);
}

/* 表头（设计稿 .tbl th）：弱化成小号大写标签 + 字距，表头是导航不是内容 */
.jc-table__th {
  font-size: var(--jc-fs-badge);
  letter-spacing: 0.08em;
  text-transform: uppercase;
  background: var(--jc-bg-elevated);
}

/* 行悬停：左侧 3px 强调内嵌条（设计稿 .tbl tbody tr:hover）—— 行高亮不再只是一整块底色 */
.jc-table__row {
  box-shadow: inset 0 0 0 transparent;
}
.jc-table__row:hover {
  box-shadow: inset 3px 0 0 var(--jc-action);
}

/* 卡片描边（设计稿 .table-wrap: inset 0 0 0 1px var(--b-subtle)；统一走 --jc-shadow-card） */
.jc-table {
  box-shadow: var(--jc-shadow-card);
}

/* 选中行（设计稿 .tr.sel）: 淡强调底 + 保持左侧强调条 */
.jc-table__row--selected,
.jc-table__row--selected:hover {
  background-color: var(--jc-bg-selected);
}
/* 展开箭头: ▸ 旋转 90° 表示展开 */
.jc-table__expander-icon {
  display: inline-block;
  font-size: 12px;
  line-height: 1;
  transition: transform var(--jc-dur-fast) var(--jc-ease-standard);
}
.jc-table__expander-icon--open {
  transform: rotate(90deg);
}
</style>
