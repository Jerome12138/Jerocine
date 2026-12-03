/**
 * EPG 展示用纯函数（无副作用，便于单测）。
 *
 * 时间一律是 **epoch 毫秒**：服务端已把 XMLTV 的「20261203180000 +0800」归一成绝对时间，
 * 这里只做「按本地时区格式化」和「进度百分比」，绝不再做时区加减 —— 否则会错档。
 */

/** 节目播放进度 0–100。数据缺失/区间非法时返回 0（不显示怪值）。 */
export function epgProgress(nowMs: number, startMs: number, stopMs: number): number {
  const span = stopMs - startMs
  if (!Number.isFinite(span) || span <= 0) return 0
  const pct = ((nowMs - startMs) / span) * 100
  if (!Number.isFinite(pct)) return 0
  return Math.min(100, Math.max(0, pct))
}

/** epoch ms → HH:mm（本地时区）。 */
export function hhmm(ms: number): string {
  const d = new Date(ms)
  if (Number.isNaN(d.getTime())) return ''
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

/** 是否已播出结束（用于定时重拉判定）。 */
export function isEnded(nowMs: number, stopMs: number): boolean {
  return Number.isFinite(stopMs) && nowMs >= stopMs
}
