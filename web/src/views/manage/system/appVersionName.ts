/**
 * 管理端 · APK 版本页的「版本号 / 构建号」纯函数（2026-12-28）。
 *
 * 用户口径（把原来的叫法改掉）：
 *   - 原来的 versionName（1.2.0 这种）→ 叫「版本号」，不能小于当前渠道版本；
 *   - 原来的 versionCode（1235 这种）→ 叫「构建号」，必须大于当前渠道版本；
 *   - 新增版本时版本号**自动按当前最新的版本号 +1（最后一段数字 +1）**：1.2.0 → 1.2.1。
 *
 * 版本大小比较的**唯一口径**（2026-12-28 用户：把版本号每一位补齐成定宽数字，再把构建号接在后面）：
 * 版本号前三段各补 3 位（000–999）+ 构建号补 4 位（0000–9999），拼成一个 13 位定宽数字串，直接比串：
 *
 *   ("1.2.0", 1234) → "0010020001234"
 *   ("1.2.1", 1000) → "0010020011000"   // 版本号更大 → 更新（构建号小也一样）
 *   ("1.2.0", 1235) → "0010020001235"   // 版本号相同 → 由最后 4 位（构建号）分大小
 *
 * 与后端 `server/internal/versionkey`、安卓 `shell-core` 的 `VersionKey` 逐行等价。
 */

/** 版本号取几段 */
export const VERSION_NAME_SEGMENTS = 3
/** 版本号每段补齐到几位（000–999） */
export const VERSION_NAME_WIDTH = 3
/** 构建号补齐到几位（0000–9999） */
export const VERSION_CODE_WIDTH = 4
/** 定宽 key 总长（3*3 + 4 = 13）；长度不等于它就是有段溢出了位宽 */
export const VERSION_KEY_LEN = VERSION_NAME_SEGMENTS * VERSION_NAME_WIDTH + VERSION_CODE_WIDTH

/** "1.2.0" → [1, 2, 0]；不是纯点分数字（可有 v 前缀）返回 null */
export function parseVersionName(v: string | null | undefined): number[] | null {
  const s = (v ?? '').trim().replace(/^v/i, '')
  if (!/^\d+(\.\d+)*$/.test(s)) return null
  return s.split('.').map((p) => Number(p))
}

/** 按位宽左补 0（超宽就原样写，串会变长 → 交给溢出兜底） */
function pad(v: number, width: number): string {
  return String(v).padStart(width, '0')
}

/**
 * (版本号, 构建号) → 定宽零填充数字串：前 3 段各 3 位 + 构建号 4 位。
 *
 *   ("1.2.0", 1234) → "0010020001234"
 *   ("1.2", 1234)   → "0010020001234"（缺位补 0）
 *   ("", 1234)      → "0000000001234"（版本号解析不了，只剩构建号）
 */
export function versionKey(versionName: string | null | undefined, versionCode: number): string {
  const parts = parseVersionName(versionName) ?? []
  let out = ''
  for (let i = 0; i < VERSION_NAME_SEGMENTS; i++) out += pad(parts[i] ?? 0, VERSION_NAME_WIDTH)
  return out + pad(versionCode, VERSION_CODE_WIDTH)
}

/** 溢出兜底：版本号段（缺位按 0）+ 构建号逐段比数字 */
function compareParts(
  aParts: number[] | null,
  aCode: number,
  bParts: number[] | null,
  bCode: number
): number {
  const a = [...(aParts ?? []), ...Array(VERSION_NAME_SEGMENTS).fill(0)].slice(0, VERSION_NAME_SEGMENTS)
  a.push(aCode)
  const b = [...(bParts ?? []), ...Array(VERSION_NAME_SEGMENTS).fill(0)].slice(0, VERSION_NAME_SEGMENTS)
  b.push(bCode)
  const n = Math.max(a.length, b.length)
  for (let i = 0; i < n; i++) {
    const x = a[i] ?? 0
    const y = b[i] ?? 0
    if (x !== y) return x < y ? -1 : 1
  }
  return 0
}

/**
 * 版本大小比较（**唯一口径**）：拼成定宽 key 直接比串；某段溢出位宽（构建号 ≥ 10000 之类）
 * 时退回逐段数字比较，结论仍然正确。返回 -1 / 0 / 1。
 */
export function compareVersions(
  a: { versionName: string; versionCode: number },
  b: { versionName: string; versionCode: number }
): number {
  const ka = versionKey(a.versionName, a.versionCode)
  const kb = versionKey(b.versionName, b.versionCode)
  if (ka.length === VERSION_KEY_LEN && kb.length === VERSION_KEY_LEN) {
    return ka === kb ? 0 : ka < kb ? -1 : 1
  }
  return compareParts(
    parseVersionName(a.versionName),
    a.versionCode,
    parseVersionName(b.versionName),
    b.versionCode
  )
}

/** 只比版本号（不带构建号）：a<b → -1，相等 → 0，a>b → 1；任一侧解析不了返回 null（不比） */
export function compareVersionNames(a: string, b: string): number | null {
  if (parseVersionName(a) === null || parseVersionName(b) === null) return null
  return compareVersions({ versionName: a, versionCode: 0 }, { versionName: b, versionCode: 0 })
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
