import { onBeforeUnmount, ref, type Ref } from 'vue'
import { listColsForWidth } from '@/utils/listCols'

/**
 * 当前每行卡片数（响应视口变化）—— 直接读 `utils/listCols.ts` 的阶梯（与 theme.css
 * `--jc-list-cols` 同口径，style-guards.spec 锁一致）。
 *
 * 用途：需要「列数 × 行数」算骨架/截断条数的地方（HomeView 骨架行、ClassifyView 骨架、
 * 结果流水线骨架、猜你喜欢截断…）。CSS 网格本身直接吃 var(--jc-list-cols) 即可，无需本件。
 */
export function useListCols(): Ref<number> {
  const cols = ref(listColsForWidth(window.innerWidth))
  function update(): void {
    cols.value = listColsForWidth(window.innerWidth)
  }
  window.addEventListener('resize', update)
  onBeforeUnmount(() => window.removeEventListener('resize', update))
  return cols
}
