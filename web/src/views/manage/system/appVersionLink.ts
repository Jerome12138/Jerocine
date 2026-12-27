/**
 * 管理端 · APK 版本页的下载链接工具（2026-12-27）。
 *
 * 纯函数、不碰 DOM —— 方便 vitest 直接锁口径：
 * - 服务端 `/manage/app-versions` 列表已经把 `apkUrl` 绝对化（跟客户端 `/app/version/latest`
 *   共用 `absolutizeAPK`），所以列表里拿到的值一般已是 `https://站点域名/filestore/apk/x.apk`；
 * - 这里再兜一层是给「刚上传、还没发布」的表单预览用：上传接口返回的是存储侧地址，
 *   可能是根相对 `/filestore/apk/x.apk`，需要补上站点域名（跟既有配置走，**不硬编码域名**）。
 */

/** 站点域名 → 可拼接的基址。空则退回当前页面 origin；不带协议时按 https 补（与服务端一致）。 */
export function apkFileBase(domain: string | null | undefined, origin: string): string {
  const d = (domain ?? '').trim().replace(/\/+$/, '')
  if (!d) return origin.replace(/\/+$/, '')
  if (/^https?:\/\//i.test(d)) return d
  return `https://${d}`
}

/** 存储侧地址 → 能直接点、能发给手机/电脑的绝对下载链接。空值返回 ''。 */
export function resolveApkLink(raw: string | null | undefined, base: string): string {
  const u = (raw ?? '').trim()
  if (!u) return ''
  if (/^https?:\/\//i.test(u)) return u
  if (u.startsWith('//')) return `https:${u}`
  const b = base.replace(/\/+$/, '')
  if (!b) return u
  return u.startsWith('/') ? `${b}${u}` : `${b}/${u}`
}

/** 从链接里取文件名（给下载按钮提示 / download 属性用）；取不到给默认名。 */
export function apkFileName(url: string): string {
  const path = (url ?? '').split(/[?#]/)[0] ?? ''
  const seg = path.split('/').filter(Boolean).pop() ?? ''
  if (!seg) return 'Jerocine.apk'
  try {
    return decodeURIComponent(seg)
  } catch {
    return seg
  }
}