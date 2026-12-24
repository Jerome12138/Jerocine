# Jerocine影视

一个自托管的在线观影平台：**多采集源自由配置、跨源集身份对齐、直播（m3u + EPG）、聚合弹幕、端侧广告过滤、Android TV / 老投影原生客户端、扫码登录**。
Web 端覆盖桌面 / 移动浏览器（UA 自适应）与管理后台；安卓 / TV 端是**独立的纯原生单包 APK**（Kotlin/Java + ExoPlayer，不含 WebView，不加载线上站点）。

> **⚠️ 免责声明**
>
> 本项目**仅供学习交流使用，禁止用于任何商业用途**。
> 项目本身不提供、不聚合任何受版权保护的影视内容，采集源与直播源均由使用者自行配置；使用者部署、采集与公开运营产生的内容版权、合规及法律风险，一律由使用者自行承担。
> 请遵守所在地法律法规，尊重版权。继续使用本项目即视为同意上述声明。

## ✨ 特色功能

- **多采集源自由编排**：XML / JSON 源随加随用，测速、自动停采、健康度与按源清空一键搞定；定时更新、手动重采都在后台完成，入库对外无缝切换
- **跨源集身份对齐（epid）**：从集名读出规范集身份（期号 / 日期 / 版本 / 打包），同一部剧在不同源的同一集自动对齐，对齐率分层统计
- **直播（IPTV）**：m3u 播放列表 + XMLTV 节目单（含咪咕源），频道中文名、隐藏排序、频道探源；播放页带「正在播 · 接下来」
- **聚合弹幕**：按片名整集匹配，播放器内弹幕显示可调，设置随账号云同步
- **端侧广告过滤**：m3u8 广告分片在播放时本地识别并跳过
- **播放体验**：ArtPlayer + hls.js；多线路按实测延迟自动择优、自动续播、跳过片头片尾、缓冲预取、触屏手势
- **热度与检索**：融合地区 / 年份权重的热度分驱动热榜、排行与相关推荐；FULLTEXT + 拼音全文检索
- **豆瓣 / TMDB 资料补齐**：按名匹配豆瓣写回评分与 ID（可改词挑候选）；TMDB 横图先列候选再回填，本地 WebP 存储
- **统一任务中心**：采集、豆瓣、横图、热榜、直播、EPG 等内置任务统一调度，进度实时、失败可重跑
- **纯原生 Android TV 客户端**：单包 APK、无 WebView，按设备能力分两档视觉；扫码登录、跨端同步、应用内自升级（强制 / 可选 + 灰度）
- **多端账号**：设备码扫码登录、观看历史与收藏跨端同步、Web 设置随账号记忆、多设备登录管理
- **设计系统与部署**：令牌化亮 / 暗主题 + 公共组件库 + `/manage/ui` 样式展示页；产物包化部署，迁移随包、整版可回滚

## 组成

| 模块 | 说明 | 技术栈 |
|---|---|---|
| `web/` | Web 单页应用：用户端（桌面 / 移动浏览器）+ 管理后台 | Vue 3.5 · Vite · TypeScript · Pinia · UnoCSS · ArtPlayer + hls.js |
| `server/` | 后端 API、采集引擎、弹幕聚合网关、直播与任务中心 | Go · Gin · GORM · go-redis · golang-migrate |
| `android/` | 安卓单包工程（纯原生）：`app`(宿主/launcher) + `tvshell`(原生壳 UI library) + `player-core`(播放器/共享层) + `shell-core`(非界面逻辑层) | Kotlin/Java · ExoPlayer/Media3 · Retrofit |
| `deploy/` | 部署编排：Docker Compose、Nginx、golang-migrate、APK 版本、弹幕聚合侧车 | Docker Compose · Nginx |
| `fixtures/` | 跨端共享测试夹具（如 m3u8 过滤算法三端一致性裁决） | JSON |

## 架构要点

- 分层：`handler → service → repository(+cache) → db`，领域层（`internal/domain`）不依赖具体基础设施
- MySQL 唯一权威真相；Redis 纯缓存（可淘汰、可回源），读路径物化宽表 + FULLTEXT 检索
- API 统一 `/api/v1` 语义化 REST，契约唯一依据 `server/openapi/openapi.yaml`
- 数据库结构由 `server/migrations/` 版本化 SQL 管理（golang-migrate），禁止运行时改表
- 采集引擎内置 XML / JSON 采集源解析、per-source 暂存与影子表 reindex；统一任务中心负责调度、进度与失败台账
- 前端设计系统：设计令牌集中在 `web/src/assets/styles/theme.css`（亮 / 暗两套语义令牌），组件在 `web/src/components/{base,manage}`；
  规范与守卫见 `web/docs/design-system.md` 与 `docs/specs/`
- 三端各自独立构建发布（web 产物由 nginx 发布；安卓不读取 web 任何产物），仅共享后端 API 与夹具

## 快速开始

```bash
# 后端（需本地 MySQL/Redis 或 docker compose 起依赖）
cd server && go run ./cmd/server

# 前端
cd web && pnpm i && pnpm dev        # http://localhost:5173，API 走 /api 反代

# 单测
cd server && go test ./...
cd web && pnpm test
```

生产部署：从零部署手册见 [`docs/部署指南.md`](./docs/部署指南.md)；日常运维命令速查见 [`deploy/README.md`](./deploy/README.md)。

## 目录结构

```text
Jerocine/
├─ web/        # Vue3 SPA（桌面/移动浏览器 + 管理端；前端产物由 nginx 独立发布）
├─ android/    # 安卓单包工程（宿主 app + 原生壳 tvshell + 共享层 player-core / shell-core）
├─ server/     # Go 后端（cmd/server 入口 + internal/ 业务 + migrations/ + openapi/）
├─ deploy/     # 部署编排（docker-compose / Dockerfile / nginx / apk / danmu）
├─ fixtures/   # 跨端共享测试夹具（m3u8 过滤算法等）
└─ docs/       # 可公开文档（部署指南 / 架构蓝图 / 环境变量 / 设计文档 / specs）
```

> ℹ️ 打 APK 与 web 构建**完全解耦**：安卓构建不读取 `web/` 的任何产物或依赖。

各模块细节见各自 README：[server](./server/README.md) · [web](./web/README.md) · [deploy](./deploy/README.md) · [android/tvshell](./android/tvshell/README.md)。

## 文档

- [`docs/部署指南.md`](./docs/部署指南.md) — 部署 / 发布 / 回滚 / 应急
- [`docs/架构蓝图.md`](./docs/架构蓝图.md) — 系统分层与模块边界
- [`docs/环境变量参考.md`](./docs/环境变量参考.md) — 后端环境变量全集
- [`docs/design/`](./docs/design/) — UI 规范（设计令牌 / 组件视觉 / 页面稿 / UX）
- [`docs/specs/`](./docs/specs/) — 当前仍在遵守的约定（管理端组件 API 与控件度量）
- [`web/docs/design-system.md`](./web/docs/design-system.md) — Web 设计系统口径（令牌 / 主题 / 组件 / 守卫）

## 致谢（Credits）

本项目受开源项目 [GoFilm](https://github.com/ProudMuBai/GoFilm)（MIT © 2023 ProudMuBai）启发，特此致谢。许可与声明见 [LICENSE](./LICENSE)。

## License

[MIT](./LICENSE) © 2026 jerome12138 (Jerocine影视)