import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'
import { LIST_COLS_LADDER } from '../../utils/listCols'

/**
 * 样式防呆（2026-11-06）—— 把当天踩过的「同特异性覆盖」三类坑固化成断言。
 *
 * 背景（本仓 CSS 两段式层叠）：
 *   virtual:uno.css  →  reset  →  theme.css（现代浏览器基线，已无 compat 兼容层）
 *   组件 <style>（随组件 chunk 注入）**晚于 theme.css**
 * 于是同一特异性下「后者胜」，产生过三次可见事故：
 *   1. theme.css 的 `.jc-hotarea{position:relative}` 压掉 UnoCSS `.absolute`
 *      → 卡角删除钮漂位/被裁；
 *   2. theme.css 的全局 `:focus-visible{outline:青}` 压掉控件的 `.outline-none`
 *      → 表单聚焦冒青色粗框（另有 focus:shadow-focus 的青色 3px 环同类）；
 *   3. 组件里 `.jc-source-tabs::-webkit-scrollbar{display:none}` 压掉 theme.css 的
 *      `.jc-scrollauto` → 滚动条永远看不见。
 * 本文件只做「静态文本断言」，不渲染组件——成本极低，但能拦住同类回归。
 */
const here = dirname(fileURLToPath(import.meta.url))
/** 读文件并剥掉注释 —— 断言只在「真实代码」上匹配, 否则会被"注释里提到该写法"误伤 */
const stripComments = (s: string): string =>
  s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '')
const read = (p: string): string => stripComments(readFileSync(resolve(here, p), 'utf8'))

describe('样式防呆：CSS 层叠陷阱', () => {
  const theme = read('./theme.css')

  it('.jc-hotarea 的 position 必须用 :where() 包住（否则压掉 .absolute/.fixed）', () => {
    expect(theme).toMatch(/:where\(\.jc-hotarea\)\s*\{[^}]*position:\s*relative/)
    // 反向：不允许裸 .jc-hotarea 直接声明 position
    expect(theme).not.toMatch(/^\.jc-hotarea\s*\{[^}]*position:/m)
  })

  it('.jc-field 聚焦必须同时清掉 outline 与 box-shadow（青框有两个来源）', () => {
    const block = theme.match(/\.jc-field:focus[\s\S]{0,500}?\n\}/)
    expect(block, '.jc-field 聚焦规则缺失').not.toBeNull()
    expect(block![0]).toMatch(/outline:\s*none/)
    expect(block![0]).toMatch(/box-shadow:\s*none/)
  })

  it('聚焦描边令牌 = 主色紫（2026-12-19 主色回紫；不得回退成蓝青/白色）', () => {
    const m = theme.match(/--jc-border-ctrl-focus:\s*([^;]+);/)
    expect(m, '--jc-border-ctrl-focus 缺失').not.toBeNull()
    expect(m![1]).toMatch(/155,\s*73,\s*231/)
  })

  it('.jc-scrollauto 常占位 + 滚动链只在「可滚」且「只锁滚动轴」时阻断', () => {
    const idle = theme.match(/\.jc-scrollauto\s*\{[^}]*\}/)?.[0] ?? ''
    expect(idle).toMatch(/scrollbar-width:\s*thin/)
    expect(idle).toMatch(/scrollbar-color:\s*transparent/)
    expect(theme).not.toMatch(/\.jc-scrollauto[^{]*\{[^}]*scrollbar-width:\s*none/)

    // 滚动链: 必须挂在 .is-scrollable + 轴向修饰上
    // 反例(2026-11-06 实测): 裸 .jc-scrollauto{overscroll-behavior:contain} 会在"无可滚内容"时
    // 把滚轮一并吃掉 → 内层不动、外层也不动。
    expect(theme).not.toMatch(/\.jc-scrollauto\s*\{[^}]*overscroll-behavior/)
    expect(theme).toMatch(/\.jc-scrollauto\.is-scrollable\.jc-scroll-x\s*\{[^}]*overscroll-behavior-x:\s*contain/)
    expect(theme).toMatch(/\.jc-scrollauto\.is-scrollable\.jc-scroll-y\s*\{[^}]*overscroll-behavior-y:\s*contain/)
    // 另一轴必须留 auto, 否则竖滚会被吃
    expect(theme).toMatch(/\.jc-scrollauto\.is-scrollable\.jc-scroll-x\s*\{[^}]*overscroll-behavior-y:\s*auto/)
    expect(theme).toMatch(/\.jc-scrollauto\.is-scrollable\.jc-scroll-y\s*\{[^}]*overscroll-behavior-x:\s*auto/)
  })

  it('用了 .jc-scrollauto 的容器都要声明滚动轴（jc-scroll-x / jc-scroll-y）', () => {
    expect(read('../../components/film/EpisodeTabs.vue')).toMatch(/jc-scrollauto jc-scroll-[xy]/)
    expect(read('../../components/layout/ManageLayout.vue')).toMatch(/jc-scrollauto jc-scroll-[xy]/)
  })

  it('选集浮窗「点外关闭」必须精确排除选集按钮（标记属性两端一致）', () => {
    // 反例(2026-11-06): 一开始把整条控制栏 .art-bottom 都排除 → 点控制条不关、点视频才关，行为不一致。
    expect(read('../../composables/usePlayer.ts')).toMatch(/setAttribute\('data-jc-episode-picker'/)
    expect(read('../../views/public/PlayView.vue')).toMatch(/closest\('\[data-jc-episode-picker\]'\)/)
    expect(read('../../views/public/PlayView.vue')).not.toMatch(/closest\('\.art-bottom'\)/)
  })

  it('组件里不得给集格写死 overscroll-behavior（会盖掉 .jc-scroll-y 的"可滚才锁"门控）', () => {
    // 反例(2026-11-06 实测): PlayView 里 `.jc-play-grid__aside :deep(.jc-episode-grid){overscroll-behavior:contain}`
    // 特异性高于 theme.css 的门控规则 → 网格无可滚内容时把滚轮整个吃掉。
    expect(read('../../views/public/PlayView.vue')).not.toMatch(/jc-episode-grid[^{]*\{[^}]*overscroll-behavior/)
  })

  it('选源条不得自行隐藏滚动条（组件样式晚于 theme.css，会盖掉 .jc-scrollauto）', () => {
    const tabs = read('../../components/film/EpisodeTabs.vue')
    expect(tabs).not.toMatch(/\.jc-source-tabs\s*\{[^}]*scrollbar-width:\s*none/)
    expect(tabs).not.toMatch(/\.jc-source-tabs::-webkit-scrollbar\s*\{[^}]*display:\s*none/)
  })

  it('桌面宽屏侧栏在 ≥1600px 必须放开显示（2026-12-15 误删事故防呆）', () => {
    // 事故: 8def111a 清理 TV 规则时把 html:not([data-mode='tv']) .jc-mnav--side { display:flex }
    // 当成 TV 规则删了 → ≥1600px 顶栏主导航隐藏(让位侧栏) + 侧栏又不显示 = 导航菜单整体消失.
    const header = read('../../components/layout/PublicHeader.vue')
    expect(header).toMatch(/@media \(min-width: 1600px\) \{\s*\.jc-mnav--side \{\s*display: flex/)
  })

  it('移动端 input 字号不被全局 16px 覆盖：防 iOS 聚焦缩放的 16px 只允许在 iOS 特性探测内', () => {
    // 2026-12-19: 原裸 @media(max-width:767px){input,textarea,select{font-size:16px!important}} 让移动端输入框
    // 反而比桌面（13/14px）还大。改为 @supports (-webkit-touch-callout:none) 圈住（仅 iOS 生效）。
    const reset = read('./reset.css')
    const iSupports = reset.indexOf('@supports (-webkit-touch-callout: none)')
    const iRule = reset.indexOf('font-size: 16px !important')
    expect(iSupports).toBeGreaterThan(-1)
    expect(iRule).toBeGreaterThan(iSupports)
  })

  it('横滚行 FilmRow 的列宽/间距/箭头样式必须在（2026-12-17 误删事故防呆）', () => {
    // 事故: 8def111a 删 Web TV 模式时把 FilmRow 整个 <style scoped> 块删了(不是只删 tv 规则)
    // → 卡片宽度 calc 与 gap 全丢 → 首页各横滚行卡片大小不一 + 无间距。
    const filmRow = read('../../components/film/FilmRow.vue')
    expect(filmRow).toMatch(/\.jc-film-row__item\s*\{[^}]*width:\s*calc\(/)
    expect(filmRow).toMatch(/\.jc-film-row__scroll\s*\{[^}]*gap:\s*var\(--jc-rail-gap\)/)
    expect(filmRow).toMatch(/\.jc-film-row__edge\s*\{[^}]*width:\s*var\(--jc-rail-edge\)/)
    expect(filmRow).toMatch(/\.jc-film-row__arrow\s*\{[^}]*position:\s*absolute/)
  })

  it('列数阶梯 CSS（--jc-list-cols 断点块）与 JS（utils/listCols.ts）逐档一致（2026-12-28）', () => {
    // JS 要按「列数 × 行数」截断条数（useGridRowsLimit / ClassifyView），读不到 CSS 变量 →
    // 两边各写一份阶梯。加档（8/9 列）时必须同步，否则截断条数会少算。
    const cssSteps: Array<{ minWidth: number; cols: number }> = []
    const re = /@media \(min-width: (\d+)px\) \{\s*:root \{[^}]*--jc-list-cols: (\d+);/g
    for (const m of theme.matchAll(re)) {
      cssSteps.push({ minWidth: Number(m[1]), cols: Number(m[2]) })
    }
    const base = theme.match(/:root \{\s*--jc-list-cols: (\d+);/)
    expect(base, '默认 --jc-list-cols 缺失').not.toBeNull()
    const css = [{ minWidth: 0, cols: Number(base![1]) }, ...cssSteps]
    expect(css).toEqual([...LIST_COLS_LADDER])
  })

  it('容器宽阶梯（--jc-container-max 断点块）：1280 → ≥1920 1520 → ≥2048 1720 → ≥2200 1920（2026-12-28）', () => {
    // 用户：27 寸屏（2560）两侧空白太多 —— ≥2048 → 8 列、≥2200 → 9 列；最高档容器定为 1920，
    // 1920 / 2048 两档容器分别调为 1520 / 1720 → 三档卡宽 186.3 / 186 / 185.8（基本一致）。
    // 9 列档断点取 2200（不是 2560）：容器 1920 要内容区 ≥1920 才用得上，
    // 而 ≥1600 左侧栏吃 276px → 视口 2196 是最早能用到的一点。
    const base = theme.match(/--jc-container-max: (\d+)px;/)?.[1]
    expect(base).toBe('1280')
    // 不再有 -2xl 变体（已并入 --jc-container-max 的断点块）
    expect(theme).not.toContain('--jc-container-max-2xl')
    const steps: Record<string, string> = {}
    const re = /@media \(min-width: (\d+)px\) \{\s*:root \{[^}]*--jc-container-max: (\d+)px;/g
    for (const m of theme.matchAll(re)) steps[m[1]!] = m[2]!
    expect(steps['1920']).toBe('1520')
    expect(steps['2048']).toBe('1720')
    expect(steps['2200']).toBe('1920')
    expect(steps['2560']).toBeUndefined()
  })

  it('播放页跟全站一起加宽、右栏（选集栏）宽度不变（2026-12-29 用户）', () => {
    // 去掉原来 1600 的单独封顶 + 播放器 1280 居中封顶 → 页面走全站容器阶梯；
    // 右栏在宽屏固定 393px（= 旧 1600 封顶时的 fr 换算值），多出来的宽度给左列（播放器）。
    const play = read('../../views/public/PlayView.vue')
    const root = play.match(/\.jc-play-view\s*\{[^}]*\}/)?.[0] ?? ''
    expect(root).not.toMatch(/max-width:\s*1600px/)
    expect(play).not.toMatch(/\.jc-player-wrap\s*\{[^}]*max-width:\s*1280px/)
    expect(play).toMatch(/@media \(min-width: 1920px\) \{[\s\S]*?\.jc-play-grid\s*\{[^}]*grid-template-columns:\s*minmax\(0, 1fr\) 393px/)
  })

  it('骨架网格跟列数阶梯走（2026-12-28）：HomeView 骨架行不再写死 2/4/7 列，改 var(--jc-list-cols)', () => {
    const home = read('../../views/public/HomeView.vue')
    const block = home.match(/\.jc-home__row-skeleton\s*\{[^}]*\}/)?.[0] ?? ''
    expect(block).toMatch(/grid-template-columns:\s*repeat\(var\(--jc-list-cols\)/)
    // 旧写死的 4/7 列断点块已删
    expect(home).not.toMatch(/\.jc-home__row-skeleton\s*\{[^}]*repeat\(7/)
    // 骨架条数也跟列数（listCols），不再写死 7
    expect(home).toContain(':count="listCols"')
  })
})
