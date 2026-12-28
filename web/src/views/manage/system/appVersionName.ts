/**
 * 管理端 · APK 版本页的「版本号 / 构建号」纯函数（2026-12-28）。
 *
 * 用户口径（把原来的叫法改掉）：
 *   - 原来的 versionName（1.2.0 这种）→ 叫「版本号」，不能小于当前渠道版本；
 *   - 原来的 versionCode（1235 这种）→ 叫「构建号」，必须大于当前渠道版本；
 *   - 新增版本时版本号**自动按当前最新的版本号 +1（最后一段数字 +1）**：1.2.0 → 1.2.1。
 *
 * 这里只放纯函数（便于 vitest 锁口径）：
 *   - parseVersionName：把 "1.2.0" 解析成数字段（解析不了返回 null，不做猜测）
 *   - compareVersionNames：点分数字逐段比（缺位按 0）；任一侧解析不了返回 null
 *   - bumpLastNumber：最后一段数字 +1（1.2.0 → 1.2.1）；找不到数字返回 ''
 */

/** "1.2.0" → [1, 2, 0]；不是纯点分数字（可有 v 前缀）返回 null */
export function parseVersionName(v: string | null | undefined): number[] | null {
  const s = (v ?? '').trim().replace(/^v/i, '')
  if (!/^\d+(\.\d+)*$/.test(s)) return null
  return s.split('.').map((p) => Number(p))
}

/** 点分数字逐段比大小：a<b → -1，相等 → 0，a>b → 1；任一侧解析不了返回 null（不比） */
export function compareVersionNames(a: string, b: string): number | null {
  const pa = parseVersionName(a)
  const pb = parseVersionName(b)
  if (!pa || !pb) return null
  const n = Math.max(pa.length, pb.length)
  for (let i = 0; i < n; i++) {
    const x = pa[i] ?? 0
    const y = pb[i] ?? 0
    if (x !== y) return x < y ? -1 : 1
  }
  return 0
}

/**
 * 版本比较的**统一口径**（2026-12-28 用户：所有判断版本的地方都基于「版本号 + 构建号」两个字段）：
 * 先比版本号（点分数字逐段比），版本号相等或解析不了（空串/带后缀）时退回比构建号。
 * 与后端 `compareVersionPair`、安卓 `UpdateDecider` 同口径。
 *
 * 返回 -1 / 0 / 1（a 小于 / 等于 / 大于 b）。
 */
export function compareVersions(
  a: { versionName: string; versionCode: number },
  b: { versionName: string; versionCode: number }
): number {
  const cmp = compareVersionNames(a.versionName, b.versionName)
  if (cmp !== null && cmp !== 0) return cmp
  if (a.versionCode === b.versionCode) return 0
  return a.versionCode < b.versionCode ? -1 : 1
}

/**
 * 版本号自动 +1：把**最后一段数字**加 1（1.2.0 → 1.2.1）。
 * 没数字 / 空串 → ''（不瞎编，界面留空让用户自己填）。
 */
export function bumpLastNumber(v: string | null | undefined): string {
  const s = (v ?? '').trim()
  if (!s) return ''
  const m = /^(.*?)(\d+)(\D*)$/.exec(s)
  if (!m) return ''
  return `${m[1]}${Number(m[2]) + 1}${m[3]}`
}