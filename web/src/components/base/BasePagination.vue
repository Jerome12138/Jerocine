<script setup lang="ts">
import { computed, watch } from 'vue'

/**
 * BasePagination —— 全站分页条（表格底部分页 / 前台网格分页共用）
 *
 * 2026-12-18 按设计稿 `.pager` 重做（管理端表格用「统计栏模式」）:
 *   左：共 N 条（showTotal） + N / 页 下拉（pageSizes 时）
 *   右：‹ 1 2 3 … 625 ›
 *   .pg = 28px 高、圆角 8、悬停淡底；当前页 = --jc-bg-selected + 内描边（不再用紫→青渐变胶囊）
 * 前台分页不传 showTotal / pageSizes → 无左侧统计，仍居中，布局不变。
 * 移动端：仍只显示「当前 / 总」文字（页码、统计、每页条数在 <768 隐藏）。
 */
interface Props {
  current: number
  pageSize: number
  total: number
  /** 桌面态显示页码数（奇数），默认 7 */
  pagerCount?: number
  /** 左侧显示「共 N 条」（管理端表格用；前台默认不显示） */
  showTotal?: boolean
  /** 统计量词：条 / 部 / 位 … */
  unit?: string
  /** 可选每页条数（>1 项时显示下拉；选中 emit update:pageSize） */
  pageSizes?: number[]
}

const props = withDefaults(defineProps<Props>(), {
  pagerCount: 7,
  showTotal: false,
  unit: '条',
  pageSizes: undefined
})

const emit = defineEmits<{
  (e: 'change', page: number): void
  (e: 'update:current', page: number): void
  (e: 'update:pageSize', size: number): void
}>()

const totalPages = computed(() =>
  Math.max(1, Math.ceil(props.total / Math.max(1, props.pageSize)))
)

const sizeOptions = computed(() => props.pageSizes ?? [])
const hasSizes = computed(() => sizeOptions.value.length > 1)
const hasAside = computed(() => props.showTotal || hasSizes.value)

// 越界钳制(复核 #2): total 收缩(如末页删空)后 current 超出总页数时,
// 只回传 update:current 让持有方归位, 不 emit change —— 避免"钳制 + 重载"双触发。
// immediate: 挂载即越界(如恢复数据后 total 变小)也要纠正一次。
watch(
  totalPages,
  (tp) => {
    if (props.current > tp) {
      emit('update:current', tp)
    }
  },
  { immediate: true }
)

const pages = computed<Array<number | '...'>>(() => {
  const total = totalPages.value
  const cur = clamp(props.current, 1, total)
  const max = Math.max(5, props.pagerCount)
  if (total <= max) {
    return Array.from({ length: total }, (_, i) => i + 1)
  }
  const half = Math.floor((max - 2) / 2) // 减去首尾
  const list: Array<number | '...'> = [1]
  let left = Math.max(2, cur - half)
  let right = Math.min(total - 1, cur + half)
  if (cur - 1 <= half) {
    right = max - 2
  }
  if (total - cur <= half) {
    left = total - (max - 3)
  }
  if (left > 2) {
    list.push('...')
  }
  for (let i = left; i <= right; i++) {
    list.push(i)
  }
  if (right < total - 1) {
    list.push('...')
  }
  list.push(total)
  return list
})

function clamp(v: number, min: number, max: number): number {
  return Math.min(Math.max(v, min), max)
}

function go(page: number): void {
  const next = clamp(page, 1, totalPages.value)
  if (next === props.current) return
  emit('update:current', next)
  emit('change', next)
}

function onSizeChange(e: Event): void {
  const v = Number((e.target as HTMLSelectElement).value)
  if (!Number.isFinite(v) || v === props.pageSize) return
  emit('update:pageSize', v)
}
</script>

<template>
  <nav
    class="jc-pagination flex items-center flex-wrap gap-[6px]"
    :class="hasAside ? 'jc-pagination--bar' : 'justify-center gap-[var(--jc-space-2)]'"
    role="navigation"
    aria-label="pagination"
  >
    <!-- 左侧统计栏（设计稿 .pager 左端）：共 N 条 + 每页条数 -->
    <div v-if="hasAside" class="jc-pagination__meta hidden md:flex items-center gap-[6px] min-w-0">
      <span v-if="props.showTotal" class="jc-pagination__total text-muted">
        共 {{ props.total }} {{ props.unit }}
      </span>
      <label v-if="hasSizes" class="jc-pagination__size relative inline-flex items-center">
        <select
          class="jc-pagination__select"
          :value="props.pageSize"
          aria-label="每页条数"
          data-focusable="true"
          @change="onSizeChange"
        >
          <option v-for="n in sizeOptions" :key="n" :value="n">{{ n }} / 页</option>
        </select>
        <svg
          class="pointer-events-none absolute right-[6px]"
          width="10"
          height="10"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="2.4"
          aria-hidden="true"
        >
          <path d="m6 9 6 6 6-6" />
        </svg>
      </label>
    </div>

    <!-- 右侧页码组 -->
    <div class="flex items-center justify-center flex-wrap gap-[6px]">
      <!-- prev -->
      <button
        class="jc-page-chip flex items-center justify-center"
        :class="current <= 1 ? 'opacity-30 pointer-events-none' : ''"
        :disabled="current <= 1"
        :data-focusable="current > 1 ? 'true' : undefined"
        :tabindex="current > 1 ? 0 : -1"
        aria-label="prev page"
        @click="go(current - 1)"
      >
        <BaseIcon name="chevron-left" size="16px" />
      </button>

      <!-- 移动端简化：仅显示当前/总 -->
      <span class="jc-page-current md:hidden text-secondary text-sm">
        {{ current }} / {{ totalPages }}
      </span>

      <!-- 桌面端页码 -->
      <template v-for="(p, idx) in pages" :key="idx + '-' + p">
        <span
          v-if="p === '...'"
          class="jc-page-ellipsis hidden md:inline-flex items-center justify-center text-muted"
          >…</span
        >
        <button
          v-else
          class="jc-page-chip hidden md:inline-flex items-center justify-center"
          :class="
            p === current
              ? 'jc-page-chip--active'
              : 'text-secondary hover:bg-[var(--jc-bg-hover)] hover:text-primary'
          "
          :data-focusable="p === current ? undefined : 'true'"
          :tabindex="p === current ? -1 : 0"
          :aria-current="p === current ? 'page' : undefined"
          @click="go(p as number)"
        >
          {{ p }}
        </button>
      </template>

      <!-- next -->
      <button
        class="jc-page-chip flex items-center justify-center"
        :class="current >= totalPages ? 'opacity-30 pointer-events-none' : ''"
        :disabled="current >= totalPages"
        :data-focusable="current < totalPages ? 'true' : undefined"
        :tabindex="current < totalPages ? 0 : -1"
        aria-label="next page"
        @click="go(current + 1)"
      >
        <BaseIcon name="chevron-right" size="16px" />
      </button>
    </div>
  </nav>
</template>

<style scoped>
/* 设计稿 .pager：12.5px 文本、6px 间距；
   表格底部的内边距由 ManageTable 的 footer 负责（12px 14px） */
.jc-pagination {
  font-size: var(--jc-fs-caption);
  color: var(--jc-text-muted);
}
.jc-pagination--bar {
  justify-content: space-between;
}

.jc-pagination__total {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.jc-pagination__size {
  flex: none;
}
.jc-pagination__select {
  appearance: none;
  height: 28px;
  min-width: 58px;
  padding: 0 20px 0 8px;
  border-radius: 8px;
  border: none;
  background: transparent;
  box-shadow: inset 0 0 0 1px var(--jc-border-default);
  color: var(--jc-text-secondary);
  font-size: var(--jc-fs-caption);
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  outline: none;
}
.jc-pagination__select:hover {
  background-color: var(--jc-bg-hover);
}
.jc-pagination__select:focus-visible {
  box-shadow: inset 0 0 0 1px var(--jc-border-ctrl-focus), var(--jc-shadow-focus-ring);
}
.jc-pagination__select option {
  background-color: var(--jc-bg-elevated);
  color: var(--jc-text-primary);
}

/* 设计稿 .pg：28px 高 / 圆角 8 / 悬停淡底 / 当前页 selected 底 + 内描边（不用渐变胶囊） */
.jc-page-chip {
  min-width: 28px;
  height: 28px;
  padding: 0 8px;
  border-radius: 8px;
  background-color: transparent;
  border: none;
  color: var(--jc-text-secondary);
  font-size: var(--jc-fs-caption);
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition:
    background-color var(--jc-dur-fast) var(--jc-ease-standard),
    color var(--jc-dur-fast) var(--jc-ease-standard);
}

/* 前台（非统计栏）沿用原尺寸档：仍按控件高令牌走，避免改前台布局 */
.jc-pagination:not(.jc-pagination--bar) .jc-page-chip {
  min-width: var(--jc-ctrl-h);
  height: var(--jc-ctrl-h);
  padding: 0 var(--jc-ctrl-px);
  border-radius: var(--jc-radius-full);
  background-color: var(--jc-bg-elevated);
  font-weight: var(--jc-fw-semibold);
  font-size: var(--jc-ctrl-fs);
}

.jc-page-chip:disabled {
  cursor: default;
}

.jc-page-chip--active {
  background-color: var(--jc-bg-selected);
  color: var(--jc-text-primary);
  font-weight: var(--jc-fw-bold);
  box-shadow: inset 0 0 0 1px var(--jc-brand-purple-strong);
}

.jc-page-ellipsis {
  min-width: 28px;
  height: 28px;
  font-size: var(--jc-fs-caption);
}
</style>