/**
 * 管理端 · APK 版本页的灰度白名单展示工具（2026-12-28）。
 *
 * 白名单库里存的是**用户 ID 的字符串数组**（`["10001","10002"]`，服务端 `versionVisibleTo`
 * 按这个口径比对）。管理端要给操作者看的是**用户名**（谁在灰度），所以这里做 ID → 用户名映射；
 * 查不到名字（用户被删了）就退回 `#id`，不能静默消失。
 */

/** 白名单原始值（可能 null / 老数据缺失）→ 规整的字符串 ID 列表（去空去重） */
export function whitelistIds(raw: Array<string | number> | null | undefined): string[] {
  const out: string[] = []
  for (const v of raw ?? []) {
    const key = String(v ?? '').trim()
    if (!key || out.includes(key)) continue
    out.push(key)
  }
  return out
}

/**
 * 白名单 → 表格里展示的用户名列表。
 * 空名单 = 全量可见（返回空数组，调用方自己决定显示「全量」）。
 */
export function whitelistNames(
  raw: Array<string | number> | null | undefined,
  nameById: Record<string, string>
): string[] {
  return whitelistIds(raw).map((id) => nameById[id] || `#${id}`)
}


/**
 * 版本分组键 = channel + 发布范围（白名单按**集合**比：顺序/空白/重复无关）。
 * 与服务端 `whitelistGroupKey(channel, whitelist)` 同口径 —— 同组同一时间只允许 1 条生效。
 */
export function versionGroupKey(row: {
  channel: number
  whitelist?: Array<string | number> | null
}): string {
  return `${row.channel}|${whitelistIds(row.whitelist).slice().sort().join(',')}`
}
