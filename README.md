# Jerocine影视

一个自托管的在线观影平台：**多采集源自由配置、端侧广告过滤、Android TV / 老投影原生支持、播放器触屏手势、扫码登录**。
Web 端覆盖桌面 / 移动浏览器（UA 自适应）与管理后台；安卓 / TV 端是**独立的纯原生单包 APK**（Kotlin/Java + ExoPlayer，不含 WebView，不加载线上站点）。

> **⚠️ 免责声明**
>
> 本项目**仅供学习交流使用，禁止用于任何商业用途**。
> 项目本身不提供、不聚合任何受版权保护的影视内容，采集源由使用者自行配置；使用者部署、采集与公开运营产生的内容版权、合规及法律风险，一律由使用者自行承担。
> 请遵守所在地法律法规，尊重版权。继续使用本项目即视为同意上述声明。

## ✨ 特色功能

- **多采集源自由配置**：管理后台可自由增删采集源（XML / JSON 解析器），按源测速、自动停采、健康度面板；支持手动采集与定时更新，采集数据先入暂存表、再影子表原子 reindex
- **端侧广告过滤**：m3u8 媒体列表在设备上本地过滤广告分片（Go 内核移植，web 与安卓各自实现），播放页展示过滤角标；服务端只提供测速样本，不代理/不过滤（2026-10-29 起服务端过滤与代理链路下线）
- **Android TV 全家桶（纯原生单包）**：
  - 单一 APK（`art.jerocine.app`）：启动即进原生壳 `NativeShellActivity`（`EntryRouterActivity` 只做无 UI 转发），
    界面与 D-pad 焦点管理全为原生实现，按设备能力分 LITE / FULL 两档视觉与动效
  - 播放器核心 `android/player-core`（ExoPlayer/Media3）：多源切换、自动续集、跳片头片尾、端侧广告过滤全在设备上完成；
    **APK 不加载 web 产物**，web 与安卓各自独立发布
- **平板 / 触屏手势**：播放页双击全屏、长按倍速、横滑快进快退，带可视化手势提示（全屏触屏）
- **扫码登录（设备码）**：Web 端扫码授权；TV / 老设备输入设备码轮询登录，登录后观看历史 / 收藏跨端同步
- **多线路播放**：同一影片聚合多采集源线路，按实测播放延迟自动排序；自动续播、自动下一集、跳过片头片尾
- **弹幕（B 站 / 腾讯双源）**：桌面与平板端在播放器上叠加 Canvas 弹幕层（danmaku-lite 引擎，500+ 同屏并发）；支持字号 / 透明度 / 显示区域 / 速度 / 同屏上限调节，可按需关闭顶部 / 底部 / 彩色弹幕；数据来自 B 站整集聚合与腾讯视频分段点播双通道，整秒弹幕经随机散布避免扎堆；移动端不开放
- **Web 设置账号云同步**：广告过滤、线路中继缓存、过滤模式、自动下一集、弹幕开关与弹幕显示设置等，登录后自动镜像到云端；换设备 / 清浏览器缓存后登录即恢复，未登录时仅本机存储
- **热度榜单体系**：hot_score 热度分 + 榜单（首页分类行 / 分类页排行榜 / 相关推荐），管理端可触发刷新
- **全文检索 + 拼音**：物化宽表 FULLTEXT 检索 + 首字母拼音索引
- **APP 自升级**：版本检查 + APK 下载，支持灰度白名单
- **设备登录管理**：单账号多设备登录数与踢出管理
- **部署自动化**：一键部署脚本（pull → 构建 → 健康检查 → 自动清双层缓存），优雅停机不打断采集

## 近期更新（2026-10）

- **老 Android 兼容**：minSdk 21（Android 5.0 起可安装），Android 6 老投影真机全链路修复；公共层 / TV 壳出包强制 lint `NewApi` 守卫，API 误用出包即拦
- **老浏览器兼容**：web 端 plugin-legacy 双产物 + Service Worker 运行时缓存，Chrome 61+ 可用（硬地板 49，Vue 3 依赖 Proxy；现代浏览器体验零变化）
- **安卓工程整合**：全部安卓代码收敛到顶层 `android/` 单 Gradle 工程（`app` + `tvshell` + `player-core`），构建链与 web 解耦，clone 后直接打 APK
- **弹幕上线**：Canvas 弹幕层（danmaku-lite 引擎），B 站 / 腾讯双源；字号 / 透明度 / 显示区域 / 速度 / 同屏上限可调，支持过滤顶部 / 底部 / 彩色弹幕；桌面与平板开放，移动端不开放
- **Web 设置账号云同步**：登录后弹幕、广告过滤、线路中继缓存、过滤模式、自动下一集等设置自动镜像云端，换设备 / 清缓存后登录即恢复

## 组成

| 模块 | 说明 | 技术栈 |
|---|---|---|
| `web/` | Web 单页应用：用户端（桌面/移动浏览器）+ 管理后台 | Vue 3.5 · Vite · TypeScript · Pinia · UnoCSS |
| `server/` | 后端 API 与采集引擎 | Go · Gin · GORM · go-redis · golang-migrate |
| `android/` | 安卓单包工程（纯原生）：`app`(宿主/launcher) + `tvshell`(原生壳 UI library) + `player-core`(播放器/共享层) + `shell-core`(非界面逻辑层) | Kotlin/Java · ExoPlayer/Media3 |
| `deploy/` | 部署编排：Docker Compose、Nginx、golang-migrate、APK 版本 | Docker Compose · Nginx |

## 架构要点

- 分层：`handler → service → repository(+cache) → db`，领域层（`internal/domain`）不依赖具体基础设施
- MySQL 唯一权威真相；Redis 纯缓存（可淘汰、可回源），读路径物化宽表 + FULLTEXT 检索
- API 统一 `/api/v1` 语义化 REST，契约唯一依据 `server/openapi/openapi.yaml`
- 数据库结构由 `server/migrations/` 版本化 SQL 管理（golang-migrate），禁止运行时改表
- 采集引擎内置 XML / JSON 采集源解析、per-source 暂存与影子表 reindex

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
└─ deploy/     # 部署编排（docker-compose / Dockerfile / nginx / apk/）
```

> ℹ️ 打 APK 与 web 构建**完全解耦**：不需要 `web/node_modules`、没有 `cap sync`、也不存在
> `web/android` junction（这些 Capacitor 时代的机制已随 Web 壳删除）。

各模块细节见各自 README：[server](./server/README.md) · [web](./web/README.md) · [deploy](./deploy/README.md)。

## 致谢（Credits）

本项目受开源项目 [GoFilm](https://github.com/ProudMuBai/GoFilm)（MIT © 2023 ProudMuBai）启发，特此致谢。许可与声明见 [LICENSE](./LICENSE)。

## License

[MIT](./LICENSE) © 2026 jerome12138 (Jerocine影视)
