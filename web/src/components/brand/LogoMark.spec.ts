import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'

/**
 * 站名字标（LogoMark）的渐变守卫。
 *
 * 2026-12-18 设计令牌化时把 `linear-gradient(135deg, #9b49e7, #ff5cc4)` 换成
 * `linear-gradient(135deg, var(--jc-brand-purple), var(--jc-brand-purple))` —— 两头同一个色 ⇒
 * 渐变变成纯色，前台左上角「Jerocine影视」的渐变色字没了（2026-12-29 用户反馈）。
 * 这里锁住：字标用 `--jc-brand-gradient-logo` 令牌，且该令牌两头必须是不同颜色（真渐变）。
 */
const here = dirname(fileURLToPath(import.meta.url))
const logo = readFileSync(resolve(here, 'LogoMark.vue'), 'utf8')
const theme = readFileSync(resolve(here, '../../assets/styles/theme.css'), 'utf8')

describe('LogoMark 站名字标渐变', () => {
  it('background-image 走 --jc-brand-gradient-logo 令牌（不再写死线性渐变）', () => {
    expect(logo).toContain('background-image: var(--jc-brand-gradient-logo)')
    expect(logo).not.toMatch(/linear-gradient\([^)]*var\(--jc-brand-purple\)[^)]*var\(--jc-brand-purple\)/)
  })

  it('令牌在暗/亮两块都有定义，且两头颜色不同（不是纯色）', () => {
    const hits = [...theme.matchAll(/--jc-brand-gradient-logo:\s*([^;]+);/g)].map((m) => m[1]!.trim())
    expect(hits.length).toBe(2) // 暗 + 亮 成对
    for (const v of hits) {
      const stops = v.replace(/^linear-gradient\([^,]+,\s*/, '').replace(/\)$/, '').split(',')
      expect(stops.length).toBeGreaterThanOrEqual(2)
      expect(stops[0]).not.toBe(stops[1])
    }
  })
})
