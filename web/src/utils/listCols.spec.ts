import { describe, expect, it } from 'vitest'
import { LIST_COLS_LADDER, listColsForWidth } from './listCols'

/**
 * 列数阶梯（2026-12-28）—— 与 theme.css 的 --jc-list-cols 断点块同口径
 * （style-guards.spec 另有一条 CSS↔JS 逐档一致防呆）。
 */
describe('listColsForWidth', () => {
  it.each([
    [0, 3],
    [479, 3],
    [480, 4],
    [767, 4],
    [768, 5],
    [1023, 5],
    [1024, 6],
    [1151, 6],
    [1152, 7],
    [1440, 7],
    [1920, 7],
    [2047, 7],
    [2048, 8],
    [2199, 8],
    [2200, 9],
    [2560, 9],
    [3840, 9]
  ])('视口 %i → %i 列', (w, cols) => {
    expect(listColsForWidth(w)).toBe(cols)
  })

  it('阶梯单调递增，从 3 起', () => {
    expect(LIST_COLS_LADDER[0]).toEqual({ minWidth: 0, cols: 3 })
    for (let i = 1; i < LIST_COLS_LADDER.length; i++) {
      expect(LIST_COLS_LADDER[i]!.cols).toBeGreaterThan(LIST_COLS_LADDER[i - 1]!.cols)
      expect(LIST_COLS_LADDER[i]!.minWidth).toBeGreaterThan(LIST_COLS_LADDER[i - 1]!.minWidth)
    }
  })
})
