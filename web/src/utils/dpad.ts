/**
 * D-pad keycode → 标准 KeyboardEvent.key 映射
 *
 * 遥控器/老内核在按下方向键时会派发数字 keyCode（无 key 字段或 key 不一致），需做归一化。
 * 播放页的键盘快捷键用它把浏览器 key 与 keyCode 统一到同一套判定。
 */

export const DPAD_KEY_MAP: Readonly<Record<number, string>> = Object.freeze({
  19: 'ArrowUp', // KEYCODE_DPAD_UP
  20: 'ArrowDown', // KEYCODE_DPAD_DOWN
  21: 'ArrowLeft', // KEYCODE_DPAD_LEFT
  22: 'ArrowRight', // KEYCODE_DPAD_RIGHT
  23: 'Enter', // KEYCODE_DPAD_CENTER
  66: 'Enter', // KEYCODE_ENTER
  4: 'Escape', // KEYCODE_BACK
  82: 'ContextMenu', // KEYCODE_MENU
  85: 'MediaPlayPause',
  87: 'MediaTrackNext',
  88: 'MediaTrackPrevious',
  89: 'MediaRewind',
  90: 'MediaFastForward'
})

/**
 * 把 KeyboardEvent 归一化为标准 key（D-pad keyCode 兜底）
 *
 * 关键：物理键盘按下可打印字符时 e.key 一定是单字符（"r" / "b" ...），
 * 而 D-pad keyCode（66/82/85/87/88/89/90）会与字母键 B/R/U/W/X/Y/Z 撞码。
 * 因此凡是单字符 key 一律直接放行，绝不按 keyCode 改写，否则会吞掉字母输入。
 * D-pad / 媒体键的 e.key 为多字符名（"ArrowLeft"/"Enter"）或缺失，不受影响。
 */
export function normalizeDpadKey(e: KeyboardEvent): string {
  if (e.key && e.key.length === 1) return e.key
  const mapped = DPAD_KEY_MAP[e.keyCode]
  return mapped ?? e.key
}
