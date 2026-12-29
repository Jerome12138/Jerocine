# 设计系统规则（令牌 · 主题 · 组件）

> 2026-12-18 建立。守护测试：`web/src/assets/styles/design-system.spec.ts`（跟 `style-guards.spec.ts` 一起跑）。
> 唯一事实来源：`web/src/assets/styles/theme.css`。

## 1. 令牌（三层）

| 层 | 内容 | 位置 |
|---|---|---|
| L1 尺度层 | 字号 / 行高 / 字距 / 间距 / 容器 / 圆角 / 控件高 / 动效 / 层级 / 断点 | `theme.css` 的 `:root`（不含颜色，不随主题变） |
| L2 语义层 | 颜色 / 蒙版 / 阴影 | `:root`（暗色默认）+ `:root[data-theme='light']`（亮色） |
| L3 组件层 | `--jc-ctrl-*` / `--jc-switch-*` / `--jc-chip-*` + `.jc-*` 通用类 | `theme.css` |

命名：`--jc-<角色>[-<状态|档位>]`。

### 硬规则（guard 强制）

1. **只有 `theme.css` 允许出现颜色字面量**（`#hex` / `rgb()` / `rgba()` / `hsla()`）。
   组件与页面（`src/**/*.vue`）一律 `var(--jc-*)`；模板 class 里也只是 `bg-[var(--jc-xxx)]`。
   唯一豁免：`components/base/BaseImage.vue`（按片名哈希生成占位封面的动态 `hsl()`）。
2. **禁止 Tailwind 调色板类**：`text-white` / `bg-black/60` / `border-white/40` 等一律禁止（亮色主题会露底）。
   需要固定白色文字用 `text-[var(--jc-on-accent)]`；媒体上的半透明叠层用 `--jc-on-media-*` / `--jc-scrim*`。
3. 亮色块只允许覆盖**颜色 / 蒙版 / 阴影**令牌；**不得**声明尺度令牌（`--jc-fs-*` / `--jc-space-*` / `--jc-ctrl-*` …），
   否则 `:root[data-theme]` 的更高特异性会压掉 `@media` 的响应式阶梯。
4. 暗色块里的「颜色类」令牌必须在亮色块里有覆盖；不随主题变的中性令牌（媒体叠层、遮罩面，如
   `--jc-text-on-media*`、`--jc-scrim*`、`--jc-mask-hero-*`、`--jc-on-accent`、`--jc-on-warning`）登记在
   `design-system.spec.ts` 的 `THEME_INVARIANT` 里，两边共用一份取值。
5. **`var(--jc-*)` 引用到的令牌必须有定义**：`.vue` 与 `reset.css` 里用到的每个 `--jc-*` 都要在 `theme.css` 已定义，
   或是**同文件注入的局部令牌**（`:style` 绑定 / `setProperty` / 组件内 `--jc-*:` 定义，如 `--jc-hero-ratio`、`--jc-ep-dur`）；
   跨组件由布局壳注入的 `--jc-side-pad` 列在守卫的 `SHARED_INJECTED` 白名单里。
   拼错的令牌（如 `--jc-on-media`）会让整条 CSS 静默失效 —— 2026-12-19 审查 R2 后加此守卫。

### 常用语义令牌速查

- 表面：`--jc-bg-base` / `--jc-bg-surface` / `--jc-bg-elevated` / `--jc-bg-inset`
- 交互填充：`--jc-bg-hover` / `--jc-bg-active` / `--jc-bg-selected`
- 文字：`--jc-text-primary` / `-secondary` / `-muted` / `-disabled` / `-link` / `-inverse`
- 边框：`--jc-border-subtle` / `-default` / `-strong` / `-ctrl` / `-ctrl-focus`
- 状态：`--jc-success(--soft)` / `--jc-warning(--soft)` / `--jc-danger(--soft)` / `--jc-info(--soft)`
- 强调：`--jc-brand-primary(-hover/-active/-soft)` / `--jc-brand-purple(-soft/-strong)` / `--jc-brand-cyan(-soft/-strong)`
  · 品牌渐变：`--jc-brand-gradient(-hover)`（紫→青，按钮/徽标用）；`--jc-brand-gradient-logo`（紫→粉，**只给站名字标 LogoMark**）
- 媒体叠层（两主题同值）：`--jc-text-on-media(-2/-3/-4)` / `--jc-border-on-media(-subtle/-strong)` /
  `--jc-on-media-hover` / `--jc-on-media-active` / `--jc-scrim(-soft/-strong)`
  · **半透明白只有 0.14(hover) / 0.24(active) 两档**；要更实的白底用 `--jc-on-accent`（实心白）/ `--jc-text-on-media(-2/-3/-4 = 1/0.82/0.62/0.45)`。
  令牌化时别把高 alpha 的白（如 0.92 的角标底）压到 0.24 档（2026-12-19 选源角标选中态就是这么透掉的）。
- 投影基色：`--jc-shadow-tint`（暗色主题改浅）/ `--jc-glow-tint`；整条阴影用 `--jc-shadow-sm/md/lg/xl/hover`
- 固定色：`--jc-on-accent`（强调底上的白字）、`--jc-on-warning`（琥珀底上的深字）、`--jc-mask-solid`（CSS mask 用）

## 1.5 主色（2026-12-19 定稿：管理端交互主色 = 品牌紫；12-18 一度试过蓝青 action，已回紫）

- **主行动色 = `--jc-action*`**（暗 `#9b49e7`→hover `#b366f5` / 亮 `#7c3aed`→hover `#6d28d9`；一组：`-hover` `-active` `-ink` `-soft` `-soft-ink` `-ring`）。
  管理端的**主按钮 / 选中态 / 激活态 / 悬停强调条 / 聚焦**全部用它：侧栏选中条、表格行 hover 3px 条与选中行底
  （`--jc-bg-selected` 紫底）、批量条、Tabs（underline/chip）、Select 当前项、Switch / Checkbox 选中、
  分页当前页、`ManageButton` 的 primary 与 gradient 兼容名（solid 实色，不画渐变）、`--jc-border-ctrl-focus`
  与 `--jc-shadow-focus-ring`。
- **青色 `--jc-brand-cyan` 只做品牌渐变的另一头**（Logo / 进度条 / 品牌字），不做交互态；
  **品牌红 `--jc-brand-primary` 只做前台标识色**（后台不用它做按钮/强调）。
- 卡片描边：`--jc-shadow-card = inset 0 0 0 1px var(--jc-border-subtle)`（四边都有，不是只有顶高光）；
  `ManageCard` 悬停升为 `--jc-border-default` + `--jc-shadow-md`；`ManagePanel` / `ManageTable` / `ManageErrorState`
  共用该环。
- 侧栏底：`linear-gradient(180deg, var(--jc-bg-surface), var(--jc-bg-base))` —— 收尾用**实色**（`--jc-bg-inset` 是半透明叠层，
  放在移动端抽屉上会透出底下的页面）。

## 1.8 主题（2026-12-19 起：亮色只对管理后台开放）

- `LIGHT_THEME_ENABLED = true`，但**亮色只在 `route.meta.layout === 'manage'` 生效**：前台 / 认证 / 错误页一律强制暗色
  （`App.vue` 监听 `route.meta.layout` → `syncThemeSurface(layout)`）；`localStorage['jc-theme']` 只记录管理后台的选择，
  回前台不改写，回后台自动恢复。
- `BaseThemeToggle` 只挂在 `ManageHeader`（`PublicHeader` 上的入口已移除）。
- `index.html` 首屏预涂：仅当路径以 `/manage` 开头且存量偏好为 `light` 才涂 `light`，其余恒暗色。
- 亮色下的后台已用探针对 ManageCard / ManagePanel / ManageTable / Tabs(.mseg) / Button / Checkbox 做过截图核对。
- **站点级「后台默认主题」**（migration 000082 `site_config.admin_default_theme`，dark / light）：
  管理端 系统设置 → 站点信息「后台默认主题」选择，保存即生效；只影响**未自选过主题**的后台用户
  （`localStorage['jc-theme']` 为空 → 用站点默认；用户手动切过以后以用户自己的为准）。
  代码：`useTheme.setDefaultThemePreference()`（`ManageLayout` onMounted 读 `siteStore.basic.adminDefaultTheme` 后调用；
  `SiteConfigView` 保存后立即调用）。
- **浏览器基线（2026-12-19）**：现代浏览器常规即可，很旧的不兼容 —— `compat.css`（Chrome/WebView <88 的 flex-gap / aspect-ratio 回退）
  与 theme.css 里 `@supports not (clamp())` 回退均已删除；构建 target es2020、无 legacy 双产物。层叠顺序只剩 `uno.css → reset.css → theme.css`。

## 2. 主题（只做 亮 / 暗 两套，不做高对比）

- 状态落在 `<html data-theme="dark|light">`；默认 dark。**没有 hc 主题**。
- **亮色当前禁用（2026-12-18，还没调好）**：`useTheme.ts` 的 `LIGHT_THEME_ENABLED = false` —— 令牌/组件/亮色块全部保留，
  但 `initTheme` 恒落 dark、`toggleTheme` / `setTheme('light')` 不生效、`BaseThemeToggle` 不渲染；
  `index.html` 预涂也不读 `localStorage`（存量 `jc-theme=light` 不生效，也不被改写）。
  恢复亮色：把 `LIGHT_THEME_ENABLED` 改 `true` + 按 `index.html` 注释把预涂改回读存储。
- 切换：`composables/useTheme.ts`（`initTheme` / `setTheme` / `toggleTheme`），入口组件 `BaseThemeToggle`
  （挂在 `PublicHeader` 与 `ManageHeader` 右侧，禁用期不渲染）。
- 持久化：`localStorage['jc-theme']`（不云同步）；`index.html` 内联脚本在首屏样式前预涂 `data-theme`、
  `color-scheme` 与 `meta[name=theme-color]`。
- 启动时 `main.ts` 调 `initTheme()` 与预涂对齐。

## 3. 组件（唯一公共组件清单）

- **通用原语（跨前台/后台）**：`components/base/*`
  `BaseButton` `BaseIcon` `BaseTag` `BaseSwitch` `BaseSwitchRow`（开关行唯一件；原 `ManageSwitchRow` 已于 2026-12-19 删除） `BaseEmpty` `BaseSkeleton`
  `BasePagination` `BaseDialog` `BaseConfirmDialog` `BaseImage` `BaseLightbox` `BaseThemeToggle`
- **管理端控件（EP 风格 API）**：`components/manage/*`
  `ManageButton` `ManageIconButton` `ManageInput` `ManageTextarea` `ManageSelect` `ManageCheckbox`
  `ManageSwitch` `ManageTabs` `ManageCard` `ManageFormField` `ManageFormActions` `ManageErrorState`
  `ManageSheet` `ManageTable` `StatusTag` `ManageCascader` `ManageImageUpload` `SchedulePicker`
  `ManageBatchBar`（.batchbar 批量操作条：已选 N 项 + 批量动作 + 取消选择；`ManageTable` `selectable` + `v-model:selected-keys` 配合）
  `ManageRankList`（.rank-row 排行行：序号 / 可选封面 / 名称 / 值；传 `to` 整行可点。埋点 Top 榜已用）
  `ManageEntityCell`（.tbl .name 名称单元：30×40 缩略 + 名称 + 副标 ID；影片列表已用）

  `ManageFormActions` 新增 `bar` + `note`（设计稿 .sticky-actions 底部操作卡形态）。
  `BaseEmpty` 新增 `variant="panel"`（设计稿 .empty：虚线边 + 30px 图标；`ManageTable` 空态已用），默认款不变。
- **管理端页面骨架（2026-12-18 设计稿「后台页面」落位）**：`components/manage/*`
  `ManagePageHeader`（页面头行：sub / #sub / #actions；**不含 h1** —— 页面标题由顶栏 `ManageHeader` 的 h1 唯一承载，见下）
  `ManagePanel`（分区卡壳：title / desc / #title / #desc / #actions；设计稿 `.panel`）
  `ManageFormGrid`（表单两列栅格：<768 一列、≥768 两列；设计稿 `.form-grid`）
  `ManageTable` 新增 `selectable`（勾选列 + 表头全选/半选，`v-model:selected-keys`）与 `expandable`（展开列 + `#expand` 插槽行，`v-model:expanded-keys`）。

### 后台页面骨架约定（按设计稿）

- **页面标题只出现一次**：顶栏 `ManageHeader` 的 `.jc-mheader__title`（h1，取 `route.meta.title`）。
  页面内不再渲染同名 h1（2026-12-18 用户指出「顶栏已有页面名，页内标题重复」）——
  `ManagePageHeader` 因此只剩页面级**副信息 + 操作行**（`sub`/`#sub` + `#actions`），两者都没有时不渲染；
  单卡整页的页面（影片详情 / 分类管理 / 集身份）`ManagePanel` 也不再写与顶栏重复的 `title`。
  所以 **路由 `meta.title` = 页面名**：改页面名要改 `routes.manage.ts` 的 `title`（顶栏与浏览器标签同源）。
- **顶栏（ManageHeader）**：左侧是面包屑「分组名 / 页面标题」——分组名取 `components/layout/manageMenu.ts`
  的 `matchManageMenuGroup(route.path)`（与侧栏菜单同一份数据，精确命中优先、否则最长前缀）；
  右侧头像左边是「刷新当前页」图标（`composables/usePageRefresh.ts` 的 `refreshManagePage()` →
  `App.vue` 的 manage RouterView key 加上 `managePageRefreshSeq` → 当前路由视图重挂载，保留登录态/主题，不整页 F5）。
  顶栏底边是 `1px solid var(--jc-border-default)` 发丝线。
- **侧栏品牌**：只有渐变品牌字「站点名 + 后台」（如 `Jerocine影视后台`），**不加 logo 图标**；平板 mini 档显示站点名首字。
- 表格页的筛选/搜索/刷新**不进** `ManagePageHeader`，仍放 `ManageTable` 的 `#toolbar`
  （`#toolbar` 只放表格工具）。
- **内容区宽度占满**（2026-12-18 用户要求）：`ManageLayout` 的 `.jc-manage-main` 不再 `max-w` 封顶/居中
  （原 D5「封顶 1440 居中」废止，`--jc-content-max-w` 令牌已删）；页面内也不得再套 `container-page`
  （它把管理页封到 1280 + 二次 gutter）——内容与 UI 稿 `.mcontent` 一致、左右只留 main 的 p-3/4/6。
- 卡片/分区标题一律用 **`ManagePanel`** 的 `title` / `desc`，不再手写
  `<section class="bg-surface rounded-card shadow-card p-..."> + <header><h2>…`。
- 成对字段用 **`ManageFormGrid`**，不再手写 `grid grid-cols-1 md:grid-cols-2 gap-...`。
- 表格 `ManageTable` 自带设计稿样式：表头小号大写 + 字距、行悬停左侧 3px 强调内嵌条、
  移动端卡片列表（`mobile-card` 插槽）与内置分页条；页面不要再包一层卡片。
- **分页条 = `BasePagination` 设计稿 `.pager` 版**：左侧「共 N 条」+「N / 页」下拉，右侧「‹ 1 2 3 … ›」
  （28px 高、圆角 8、当前页 `--jc-bg-selected` + 内描边，不再用渐变胶囊）。`ManageTable` 内置分页条
  **默认带「共 N 条」**（`totalUnit` 可改量词，如「部」）；`page-sizes` 传了才出「N / 页」下拉，
  选中 emit `update:pageSize`，页面用 `@update:page-size="paged.pageSize.value = $event"` 接（`usePagedList`
  已 watch pageSize → 回第 1 页重拉）。
- **统计数字的位置**（2026-12-18 用户要求，不再堆在页头 `sub`）：
  · 总量「共 N 条」→ 分页条左端（`ManageTable` 自动带，页面不再写进 `sub`）；
  · 状态分布（如采集源「健康/降级/已停采/未测」）→ 表格 `#toolbar` 里的 `ManageTabs` 筛选 chip（带计数、可点筛选）；
  · 非分页列表（在线会话）的条数 → 表格 `#toolbar` 文本。
- **组件级设计稿对齐（2026-12-18 第二轮）**：`ManageCard` 可传 `sparkline`（.spark 折线）/`delta`+`deltaDir`（.tile__pill），
  卡片有顶部渐变高光与悬停上移；`ManagePanel` 顶部 1px 渐变高光；侧栏渐变底 + 选中项横向渐变 3px 条；
  `ManageTabs` 新增 `variant="chip"`（设计稿 .chip 筛选片，采集源健康档位已用）；`ManageInput` 新增 `prefixIcon`
  （搜索框内嵌放大镜，`.jc-input-wrap` 包裹、input 带 `jc-field--prefix`）。
- **表单输入类控件：未聚焦不画边框，靠底色区分**（2026-12-19 用户要求，回到「上一版」的观感）：
  `ManageInput` / `ManageTextarea` / `ManageSelect` 触发钮 / `BasePasswordField` 一律
  `bg-[var(--jc-field-bg)] + border-transparent`，聚焦才出 `border-ctrl-focus` 描边 + 聚焦环。
  新令牌 `--jc-field-bg`（暗 `#1c1d22` / 亮 `rgba(15,18,22,.05)`）—— 亮色下 `--jc-bg-elevated` 是白=卡片面，
  不能拿来当输入框底色，所以单列这个令牌。
- **描边按钮（`variant="outline"` / EP plain）降级为次要按钮**：边框对齐设计稿 `.btn--secondary` 用
  `--jc-border-default`（原 `border-strong` 太重）；**不再当常用按钮**——工具栏/批量条/常用操作改用
  `gradient`（主操作）或 `ghost`（次操作），描边留给错误态「重试」这类低频次要动作。
- **控件同排等高**：`ManageTabs` 的 segment 容器高 = `--jc-ctrl-h`（项 `h-full`，不再用 `min-h` 撑出 36px）；
  工具栏里包按钮的普通 `div` 用 `flex items-center`（避免行盒/空白撑高）。
- **移动端字号跟令牌走**：原先 `reset.css` 的 `@media(max-width:767px){input…font-size:16px!important}`
  让移动端输入框比桌面（13/14px）还大 —— 已撤，只在 `@supports (-webkit-touch-callout: none)`（iOS Safari）
  里保留 16px 防聚焦缩放兜底（`PublicHeader` 搜索框同款处理）。
- **移动端筛选抽屉只在影片管理用**：其余列表页（用户管理 / 注册审核 / 采集失败台账）顶部工具栏已展示全部
  条件，不再挂 `mobile-filter-drawer` / `#mobile-toolbar`（卡片态直接沿用 `#toolbar` 内联工具栏）。
- **管理端文档级滚动溢出**（组件样式页"下滑到空白区"的根因）：`ManageCheckbox` 画了 `absolute` 的隐式
  checkbox 但根 label 没定位 → 绝对定位盒以视口为包含块逃出 `.jc-manage-main` 的裁剪 → 文档 scrollHeight
  被撑大、窗口可滚到空白。已给 checkbox 根补 `relative`，并给 `.jc-manage-main` 补 `relative` 当兜底容器。
- **页面级「刷新」按钮已撤**：管理后台只在顶栏 `ManageHeader` 有唯一的「刷新当前页」图标（`refreshManagePage()`
  → 当前视图重挂载）；页面页头/工具栏不再放「刷新 / 手动刷新」按钮（`重试`、`立即刷新榜单`、`刷新指标` 这类
  具体动作按钮保留）。
- **侧栏菜单五段**：概览 / 内容 / 采集与任务 / 用户 / 系统（`manageMenu.ts`）。原「采集任务」页
  （CollectJobsView）已删——功能被任务中心「近期任务」页签覆盖。

### 重复控件对的处置（2026-12-19 定）

| 对 | 处置 | 理由 |
|---|---|---|
| `BaseButton` / `ManageButton` | **并存，分工**：前台与认证只用 BaseButton（variant 风格）；后台只用 ManageButton（EP 风格 type/plain/size）。后台页面不得再引 BaseButton | API 风格不同，强行合并会破坏 30+ 后台调用点与前台 18 处调用 |
| `BaseSwitch` / `ManageSwitch` | **并存，同色**：两件共用 `--jc-action`（选中）/ `--jc-toggle-off`（未选）令牌，视觉一致；BaseSwitch 是纯视觉件（前台 SettingsView / 跳过弹窗），ManageSwitch 带 loading / 内联文字 / size | 之前 BaseSwitch 选中用品牌红、未选用 `--jc-bg-surface`（同底色→看不见），已改成同一套令牌 |
| `BaseSwitchRow` / `ManageSwitchRow` | **合并**：删 `ManageSwitchRow`（唯一调用点是展示页）；开关行统一用 `BaseSwitchRow` | 真正的重复件；BaseSwitchRow 已有 role=switch / aria-checked / 整行可点 |
| `BaseTag` / `StatusTag` | **不是重复**：StatusTag 是 BaseTag 的「状态值 → 标签」映射薄壳（8 行），保留 | 复用关系，不是两份实现 |

### 硬规则

1. **有公共组件就不许自己写**：视图不得裸写 `<button>` / `<input>` / `<textarea>` / `<select>`；
   统计卡用 `ManageCard`（图标底色走语义 `tone`，禁止传 `tint="from-[#xxx]"` 这类色值类）；
   对话框/抽屉用 `BaseDialog` / `ManageSheet`；空态/错误/骨架用 `BaseEmpty` / `ManageErrorState` / `BaseSkeleton`。
2. 现有存量裸控件守住**只减不增**基线（`design-system.spec.ts` 的 `BASELINE = 46`）：
   每把一处接到公共组件上，就把基线同步减掉对应数量。
3. 公共组件展示页：**管理后台 `/manage/ui`（「组件样式」菜单）**，即设计系统的可视化验收页；
   新增公共组件必须同时补到这一页。
4. 后台页面适配：三端（mobile <768 / tablet 768~1279 / desktop ≥1280）由令牌与布局壳负责，
   组件内不写 `@media` 改尺寸；`ManageSheet` 移动端自动降级为底部抽屉。

## 4. 校验

```bash
cd web
npx vitest run src/assets/styles/design-system.spec.ts src/assets/styles/style-guards.spec.ts
npm run type-check
```