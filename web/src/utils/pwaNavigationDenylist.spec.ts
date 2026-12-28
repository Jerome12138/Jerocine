import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'

/**
 * PWA navigateFallback 不得吞掉静态文件路径（2026-12-28 实报）。
 *
 * 症状：点管理端安装包链接（或往地址栏粘 /apk/xxx.apk）→ 看到站点的 404 页「页面失踪了」，
 * 但 curl 直取是 200。根因：Service Worker 的 navigateFallback 把「导航请求」一律回 precache 的
 * index.html（denylist 之前只排除 /api/）→ 前端路由匹配不到 /apk/... → 404 视图。
 * 锁：denylist 必须覆盖 /api/、/apk/、/filestore/。
 *
 * 2026-12-28 用户：不再兼顾 /statics/ 等历史前缀（线上已不提供该目录），已从 denylist 去掉。
 */
describe('PWA navigateFallbackDenylist', () => {
  const here = dirname(fileURLToPath(import.meta.url))
  const cfg = readFileSync(resolve(here, '../..', 'vite.config.ts'), 'utf8')
  const line = cfg.split('\n').find((l) => l.includes('navigateFallbackDenylist')) ?? ''
  // 合成为可直接比较的前缀集合（源码里是 /^\/apk\// 这种转义写法）
  const prefixes = [...line.matchAll(/\^\\\/([a-z]+)\\\//g)].map((m) => m[1])

  it.each(['api', 'apk', 'filestore'])('denylist 含 /%s/', (p) => {
    expect(prefixes).toContain(p)
  })
})