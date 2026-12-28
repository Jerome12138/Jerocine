import { describe, it, expect } from 'vitest'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve, relative } from 'node:path'

/**
 * 设计系统纪律（2026-12-18 统一）—— 把「令牌/主题/组件」三件事固化成断言。
 *
 * 1. 令牌唯一事实来源 = theme.css；亮/暗两套语义颜色必须成对，且亮色块不得混入尺度令牌。
 * 2. 主题只有 亮/暗 两套（不做高对比主题），切换属性是 <html data-theme>。
 * 3. 组件与页面不得出现颜色字面量（hex / rgb() / rgba() / hsl()）—— 颜色一律 var(--jc-*)。
 * 4. 「有公共组件就不许自己写控件」：视图里的裸 <button>/<input>/<textarea> 只减不增（基线见 BASELINE）。
 * 5. `var(--jc-*)` 引用到的令牌必须在 theme.css 有定义，或是同文件注入的局部令牌（R2/R5：拼错的令牌
 *    `--jc-on-media` / `--jc-border` 等会让整条 CSS 静默失效，此前没有守卫）。
 */
const here = dirname(fileURLToPath(import.meta.url))
const SRC = resolve(here, '../..')
const theme = readFileSync(resolve(here, 'theme.css'), 'utf8').split(String.fromCharCode(13)).join('')
const stripComments = (s: string): string =>
  s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '')

function block(startMarker: string): string {
  const i = theme.indexOf(startMarker)
  expect(i, `theme.css 缺少块: ${startMarker}`).toBeGreaterThan(-1)
  const j = theme.indexOf('\n}\n', i)
  return theme.slice(i, j)
}

function walkVue(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = resolve(dir, name)
    if (statSync(p).isDirectory()) walkVue(p, out)
    else if (p.endsWith('.vue')) out.push(p)
  }
  return out
}

/** 不随主题变的中性令牌（媒体叠层 / 遮罩面）—— 两个主题块共用一份取值 */
const THEME_INVARIANT = new Set([
  '--jc-bg-media', '--jc-mask-solid', '--jc-on-accent', '--jc-on-warning',
  '--jc-mask-hero-bottom', '--jc-mask-hero-left', '--jc-mask-card-hover',
  '--jc-text-on-media', '--jc-text-on-media-2', '--jc-text-on-media-3', '--jc-text-on-media-4',
  '--jc-border-on-media', '--jc-border-on-media-subtle', '--jc-border-on-media-strong',
  '--jc-on-media-hover', '--jc-on-media-active',
  '--jc-scrim', '--jc-scrim-soft', '--jc-scrim-strong',
  '--jc-progress-fg'
])

describe('设计令牌 & 主题（两套：dark / light）', () => {
  it('只有暗色(:root 默认) + 亮色(:root[data-theme=light]) 两块主题；不含 hc 高对比主题', () => {
    expect(theme).toContain(":root[data-theme='light']")
    expect(theme).not.toMatch(/data-theme=["']hc["']/)
    expect(theme).not.toMatch(/:root\[data-theme=['"]dark['"]\]/)
  })

  it('所有随主题变的颜色/蒙版/阴影令牌都在亮色块里成对定义', () => {
    const dark = block(':root {')
    const light = block(":root[data-theme='light'] {")
    const pairs = (s: string): Record<string, string> =>
      Object.fromEntries(
        [...s.matchAll(/(--jc-[a-z0-9-]+)\s*:\s*([^;]+);/g)].map((m) => [m[1], m[2]])
      )
    const dk = pairs(dark)
    const lk = pairs(light)
    const colorish = Object.keys(dk).filter((k) => /#[0-9a-fA-F]{3,8}|rgba?\(|hsl\(|linear-gradient/.test(dk[k]))
    const missing = colorish.filter((k) => !THEME_INVARIANT.has(k) && !(k in lk))
    expect(missing, '亮色块缺这些颜色令牌（要么补亮色取值，要么列入 THEME_INVARIANT）').toEqual([])
    // 亮色块不得定义暗色块里没有的令牌（拼写漂移）
    expect(Object.keys(lk).filter((k) => !(k in dk))).toEqual([])
  })

  it('亮色块不得声明尺度令牌（字号/间距/控件高/圆角/动效/层级 —— 否则压掉 @media 阶梯）', () => {
    const light = block(":root[data-theme='light'] {")
    const keys = [...light.matchAll(/(--jc-[a-z0-9-]+)\s*:/g)].map((m) => m[1])
    const sizeish = keys.filter((k) =>
      /^--jc-(fs|fw|lh|tracking|space|container|gutter|ctrl|switch|chip|radius|dur|ease|z|bp|list|rail)/.test(k)
    )
    expect(sizeish).toEqual([])
  })

  it('index.html 首屏预涂与 useTheme 对齐：默认暗色；亮色禁用期预涂恒为暗色', () => {
    const html = readFileSync(resolve(SRC, '../index.html'), 'utf8')
    const composable = readFileSync(resolve(SRC, 'composables/useTheme.ts'), 'utf8')
    expect(html).toMatch(/data-theme="dark"/)
    expect(composable).toMatch(/THEME_STORAGE_KEY = 'jc-theme'/)
    expect(composable).not.toMatch(/hc/)
    // 预涂脚本正文：先剥掉 /* */ 注释（恢复指引里写了示例代码，不能当真实逻辑匹配）
    const m = html.match(/<script>\s*\/\* 首屏预涂[\s\S]*?<\/script>/)
    expect(m, 'index.html 缺少首屏预涂脚本').not.toBeNull()
    const body = stripComments(m![0])
    const lightEnabled = /export const LIGHT_THEME_ENABLED\s*=\s*true/.test(composable)
    if (lightEnabled) {
      expect(body).toContain("localStorage.getItem('jc-theme')")
      // 亮色只给管理后台：预涂也只在 /manage 路径下才可能涂 light
      expect(body).toContain("location.pathname.indexOf('/manage') === 0")
    } else {
      // 亮色禁用期：不读存储、恒暗色（避免存量 jc-theme=light 的用户进来仍是亮色）
      expect(body).toMatch(/var t = 'dark'/)
      expect(body).not.toContain("localStorage.getItem('jc-theme')")
    }
  })

  // 2026-12-28 用户：管理后台整页刷新时先给一个整页加载动效（之前一直是白屏）。
  // 占位必须在 #app 内 —— Vue 挂载时会把 #app 里内容清空（app.mount 前 textContent=''），
  // 所以不需要额外的隐藏/移除逻辑；写在外面反而要手动删。
  it('index.html 首屏启动占位（boot splash）在 #app 内，且带旋转动画与亮色适配', () => {
    const html = readFileSync(resolve(SRC, '../index.html'), 'utf8')
    const app = html.match(/<div id="app">([\s\S]*?)<\/div>\s*<script/)
    expect(app, 'index.html 应有 <div id="app"> 容器').not.toBeNull()
    expect(app![1]).toContain('jc-boot')
    expect(app![1]).toContain('jc-boot__spinner')
    expect(app![1]).toContain('jc-boot__text')
    expect(html).toContain('@keyframes jc-boot-spin')
    expect(html).toContain('html[data-theme="light"] .jc-boot__spinner')
  })
})

describe('颜色字面量零容忍（唯一允许 hex/rgb 的位置是 theme.css）', () => {
  /** 唯一豁免：BaseImage 用片名哈希生成占位封面的渐变（数据驱动色相，不是设计色） */
  const ALLOW = new Set([resolve(SRC, 'components/base/BaseImage.vue')])
  const COLOR = /#[0-9a-fA-F]{3,8}\b|rgba?\(|hsla?\(/

  it('组件与页面不得出现颜色字面量（包括模板 class / inline style / <style>）', () => {
    const vuln: string[] = []
    for (const f of walkVue(SRC)) {
      if (ALLOW.has(f)) continue
      const text = stripComments(readFileSync(f, 'utf8'))
      for (const m of text.matchAll(/\b(?:color|background|border|fill|stroke|shadow|gradient)[^;\n]*/g)) {
        if (COLOR.test(m[0])) vuln.push(`${relative(SRC, f)} :: ${m[0].slice(0, 80)}`)
      }
      for (const m of text.matchAll(/\[(#[0-9a-fA-F]{3,8}|rgba?\([^\]]+)\)/g)) {
        vuln.push(`${relative(SRC, f)} :: ${m[0].slice(0, 80)}`)
      }
      for (const m of text.matchAll(/=["'][^"']*(?:#[0-9a-fA-F]{3,8}\b|rgba?\([^"']*)[^"']*["']/g)) {
        vuln.push(`${relative(SRC, f)} :: ${m[0].slice(0, 80)}`)
      }
    }
    expect([...new Set(vuln)]).toEqual([])
  })

  it('禁止 Tailwind 调色板类（text-white / bg-black/60 等）—— 亮色主题会因此露底', () => {
    const PALETTE =
      /\b(?:text|bg|border|ring|from|to|via)-(?:white|black|gray|slate|zinc|neutral|red|green|blue|yellow|amber|orange|purple|violet|cyan|emerald|rose|indigo|pink|sky)(?:-\d+)?(?:\/\d+)?\b/g
    const vuln: string[] = []
    for (const f of walkVue(SRC)) {
      const text = stripComments(readFileSync(f, 'utf8'))
      for (const m of text.matchAll(PALETTE)) vuln.push(`${relative(SRC, f)} :: ${m[0]}`)
    }
    expect([...new Set(vuln)]).toEqual([])
  })
})

describe('组件复用纪律（有公共组件就不许自己写控件）', () => {
  const RAW_CONTROL = /<(button|input|textarea|select)\b/g
  /** 存量基线（2026-12-19）：只减不增。改完一处就顺手把基线调低（见 web/docs/design-system.md）。
   *  44 → 45：SourceCollectDialog 新增 1 个候选行 <button>（与 DoubanMatchDialog 同款列表行，非裸表单控件）
   *  45 → 46：BackdropFillDialog 改候选条目列表，同样新增 1 个候选行 <button> */
  const BASELINE = 46

  it('视图里裸写表单/按钮控件的数量不得超过基线（只减不增）', () => {
    let n = 0
    for (const f of walkVue(resolve(SRC, 'views'))) {
      const text = stripComments(readFileSync(f, 'utf8'))
      n += [...text.matchAll(RAW_CONTROL)].length
    }
    expect(n).toBeLessThanOrEqual(BASELINE)
  })
})

describe('主色统一（管理端交互主色 = action 紫，2026-12-19 回紫）', () => {
  const ACTIONS = [
    '--jc-action', '--jc-action-hover', '--jc-action-active', '--jc-action-ink',
    '--jc-action-soft', '--jc-action-soft-ink', '--jc-action-ring'
  ]
  it('action 令牌在暗/亮两块都有取值', () => {
    const dark = block(':root {')
    const light = block(":root[data-theme='light'] {")
    for (const k of ACTIONS) {
      expect(dark, '暗色缺 ' + k).toContain(k + ':')
      expect(light, '亮色缺 ' + k).toContain(k + ':')
    }
  })

  it('选中底 --jc-bg-selected 用主色紫（与 action 同源；不再用蓝青 rgb），--jc-shadow-card 卡片描边环有定义', () => {
    const vals = [...theme.matchAll(/--jc-bg-selected:\s*([^;]+);/g)].map((m) => m[1])
    expect(vals.length).toBeGreaterThanOrEqual(2)
    for (const v of vals) expect(v).toMatch(/155,\s*73,\s*231|124,\s*58,\s*237/)
    expect(theme).toContain('--jc-shadow-card:')
  })

  it('action 主色 = 紫：暗色块 action 取品牌紫 #9b49e7（不得回退成蓝青）', () => {
    const dark = block(':root {')
    expect(dark).toMatch(/--jc-action:\s*#9b49e7/)
    const light = block(":root[data-theme='light'] {")
    expect(light).toMatch(/--jc-action:\s*#7c3aed/)
  })
})

describe('令牌引用必须有定义（var(--jc-*) 不得指向不存在的令牌）', () => {
  const DEFINED = new Set([...theme.matchAll(/(--jc-[a-z0-9-]+)\s*:/g)].map((m) => m[1]))

  /** 跨组件共享的「运行时注入令牌」（由布局壳注入、后代组件继承使用 —— 如 PublicLayout 注入的侧栏留白） */
  const SHARED_INJECTED = new Set(['--jc-side-pad'])

  /** 组件内自己注入的局部令牌（<style> / :style 对象键 / setProperty）—— 同文件出现即算有定义 */
  function localTokens(text: string): Set<string> {
    const local = new Set<string>()
    for (const m of text.matchAll(/(?<![\w-])(--jc-[a-z0-9-]+)\s*:/g)) local.add(m[1])
    for (const m of text.matchAll(/setProperty\(\s*['"`](--jc-[a-z0-9-]+)/g)) local.add(m[1])
    for (const m of text.matchAll(/['"](--jc-[a-z0-9-]+)['"]\s*:/g)) local.add(m[1])
    return local
  }

  it('src 下 .vue 与 reset.css 的 var(--jc-*) 全都在 theme.css 有定义（或同文件注入）', () => {
    const vuln: string[] = []
    const files = [...walkVue(SRC), resolve(here, 'reset.css')]
    for (const f of files) {
      const text = stripComments(readFileSync(f, 'utf8'))
      const local = localTokens(text)
      for (const m of text.matchAll(/var\(\s*(--jc-[a-z0-9-]+)/g)) {
        const tok = m[1]
        if (DEFINED.has(tok) || local.has(tok) || SHARED_INJECTED.has(tok)) continue
        vuln.push(`${relative(SRC, f)} :: ${tok}`)
      }
      // 带引号的动态拼名（如 var(--jc-x-${n})）不在本守卫范围
    }
    expect([...new Set(vuln)]).toEqual([])
  })
})
