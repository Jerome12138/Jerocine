/**
 * 复制文本到剪贴板（管理端/公开页共用，2026-12-28 从 AppVersionView 抽出）。
 *
 * 优先 `navigator.clipboard.writeText`；不可用或抛错（非 https 的非安全上下文 / 未聚焦 / 权限被拒）
 * 退回 textarea + `document.execCommand('copy')`，并**看它的布尔返回值** —— 以前忽略了返回值，
 * 失败也照样报「已复制」。
 */
export async function copyText(text: string): Promise<boolean> {
  if (!text) return false
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // 落到下面的 execCommand 兜底
    }
  }
  if (typeof document === 'undefined') return false
  const t = document.createElement('textarea')
  t.value = text
  t.setAttribute('readonly', '')
  t.style.position = 'fixed'
  t.style.opacity = '0'
  document.body.appendChild(t)
  try {
    t.select()
    return document.execCommand('copy') === true
  } catch {
    return false
  } finally {
    document.body.removeChild(t)
  }
}