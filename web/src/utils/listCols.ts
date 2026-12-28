/**
 * 列表每行卡片数的 JS 阶梯（2026-12-28）。
 *
 * 必须与 `theme.css` 的 `--jc-list-cols` 断点块**逐档一致**（style-guards.spec 有防呆锁）：
 *   3 / 4 / 5 / 6 / 7 / 8 / 9  ←  移动 / ≥480 / ≥768 / ≥1024 / ≥1152 / ≥2048 / ≥2200
 *
 * 为什么 JS 也要算：`useGridRowsLimit`（猜你喜欢 / 相关推荐）与 `ClassifyView`（分类三段）
 * 要按「列数 × 行数」截断条数，而 CSS 变量在 JS 里读不到。
 */
export const LIST_COLS_LADDER: ReadonlyArray<{ minWidth: number; cols: number }> = [
  { minWidth: 0, cols: 3 },
  { minWidth: 480, cols: 4 },
  { minWidth: 768, cols: 5 },
  { minWidth: 1024, cols: 6 },
  { minWidth: 1152, cols: 7 },
  { minWidth: 2048, cols: 8 },
  { minWidth: 2200, cols: 9 }
]

/** 视口宽 → 当前每行卡片数（与 theme.css --jc-list-cols 同口径） */
export function listColsForWidth(w: number): number {
  let cols = LIST_COLS_LADDER[0]!.cols
  for (const step of LIST_COLS_LADDER) {
    if (w >= step.minWidth) cols = step.cols
  }
  return cols
}
