# jerocine-web

Jerocine影视 Web 客户端（用户端 + 管理端），面向**桌面 / 移动浏览器**。
安卓 / TV 端是另一个独立的纯原生工程（`../android`），本目录产物**不进 APK**。

## 技术栈

- Vue 3.5 + Vite 5 + TypeScript 5
- Pinia 2 + Vue Router 4
- UnoCSS（preset-uno + attributify + icons）
- axios + @vueuse/core + ArtPlayer 5.4 + hls.js + mpegts.js（直播）
- 弹幕渲染 artplayer-plugin-danmuku（danmaku-lite）、二维码 qrcode（扫码登录）

## 开发

```bash
pnpm install
pnpm dev          # 启动 :3600，代理 /api → 127.0.0.1:3601
pnpm type-check   # 类型检查
pnpm build        # 产物输出 dist/（含 vue-tsc 严格类型门禁，CI/部署以此为准）
```

## 目录约定

- `src/api/`     接口模块（业务域拆分，以 `server/openapi/openapi.yaml` 为契约真相）
- `src/stores/`  Pinia 全局状态
- `src/router/`  路由（public + manage 双布局）
- `src/views/`   页面视图（按业务域归档）
- `src/components/{base,layout,film}/` 自动注册的 base 组件 + 布局壳 + 影视业务组件
- `src/composables/` 组合式工具
- `src/types/`   DTO / 接口类型
- `src/utils/`   通用工具

视觉与交互规范见仓库根 `docs/design/`（design-tokens / components-spec / ux-design-v2）；
设计系统口径（令牌 / 亮暗主题 / 公共组件 / 守卫）见 `web/docs/design-system.md`，样式层叠约定见 `web/docs/css-architecture.md`。
管理端公共组件展示页：`/manage/ui`（「组件样式」菜单）。

## 三套视图模式

通过 `<html data-mode="mobile|tablet|desktop">` 切换（三档）：

- 自动检测：视口宽度
- 详见 `src/composables/useViewMode.ts`

## 编码守则

- 遵循分层与命名约定；不做"兼容旧字段"的冗余映射。
- 严格模式（`noUncheckedIndexedAccess`）下注意索引访问的 `T | undefined`。
- 组件必须补齐 空/错/loading 三态；视觉 token 一律引用 `--jc-*` CSS 变量，不写裸值。

## 与安卓端的关系

Web 端与安卓端**完全独立**：

- 本目录 `pnpm build` 产物（`dist/`）由 nginx 发布，只服务浏览器用户；
- 安卓 / TV 是仓库根 `../android` 里的纯原生工程（Kotlin/Java + ExoPlayer），**不含 WebView、不加载本目录产物**，
  打包入口是仓库根 `scripts/build-android.sh all`；
- 本目录不含任何壳相关的配置、脚本或插件依赖；`package.json` 里只有 web 自身需要的依赖。
- 设置、历史、跳过片头片尾**各端各存一份**（web 存 localStorage，安卓存私有 prefs），两端之间没有桥接同步。
