# Jerocine — 项目协作说明 (CLAUDE.md)

在线观影站。前端 `web/`（Vue3 + Vite + TS + Pinia + UnoCSS，一套代码服务 desktop/mobile/tv，经 Capacitor 8 打成 Android APK），后端 `server/`（Go/Gin + GORM + go-redis），`deploy/` 为 Docker Compose 部署。

## ⚠️ 安卓播放器架构事实（agent 先读，勿混淆）

- **web 壳 APK 与 TV 版使用同一个原生安卓播放器**：`android/player-core` 的 `PlayerActivity`（ExoPlayer/Media3 系）。
  **不是网页播放器**。前端 `web/src/views/public/PlayView.vue`（ArtPlayer）**只在纯 web 端渲染**。
- 壳（顶层 `android/` 工程）内 `/play` 路由被 router 守卫拦截 → 直接调 `jerocine.playPlaylist` 派发**原生播放器**；
  `PlayView` 在原生上**根本不挂载**。因此前端样式/行为改动对原生播放器**无效**。
- **安卓端的一切播放器 UI（控制栏/弹窗/抽屉/过滤提示/下载面板）都是原生实现**（player-core），
  桌面 web 才用 SPA 里的网页播放器组件。做播放器相关功能时**先在 `android/player-core` 里找**，别在 web 前端里找。
- 详细机制（派发入口/广告过滤阶梯/预取）见下文「Android APK（Capacitor 壳）」小节。

## 仓库边界（先判断再落笔）

本仓库是**公开代码仓**，只放两类内容：

1. **代码**：`server/` `web/` `android/` `deploy/`；
2. **可公开的通用文档**：部署指南、架构蓝图、README、OpenAPI（放 `docs/`）。

**不要放进来**：个人笔记、工作日志、服务器运维档案/快照、内网地址或端口拓扑、账号与环境细节、任务跟踪——这些属于维护者的**私有开发仓库**（Harness），与本仓分离维护。若发现本仓出现此类内容，提醒维护者移走。拿不准一个文件是否可公开时：默认不放本仓。

**`docs/specs/` 的收口规则**（2026-12-04 整理）：只放**当前仍在遵守的活约定**——
`manage-ui-spec.md`（管理端组件 API/行为）、`manage-controls-spec.md`（控件度量与 §9 速查）。
**一次性批次执行期的 plan/spec**（迁移 A~D、组件化二期、buffer-perf、player-fix 等）随批次结束
归档到 Harness，不留在本仓：它们写的是「当时那条分支上怎么执行」，对 clone 下来的人没有约束力。

---

## 开发约定

- **API 契约真相**：`server/openapi/openapi.yaml`。前后端改动以契约为准。
- **本地 web dev 连后端**：默认 `/api` 走 Vite 代理 → `127.0.0.1:3601`（本地 Go 后端）。要连**线上后端**必须用 `JEROCINE_DEV_PROXY=https://jerocine.art pnpm dev`（vite.config.ts 内置的代理开关），**不要**用 `.env.local` + `VITE_API_BASE`（dev 下不生效，请求仍走代理，本地后端没起时页面接口全是 500）。
- **UI 一律公共组件 + 设计令牌优先（硬规则）**：表格/页签/状态标签/按钮/表单/弹窗/分页/空态/错误态
  先用 `web/src/components/{base,manage}` 的现有组件，颜色字号只准用 `theme.css` 的语义类
  （`text-primary/secondary/muted`、`bg-surface/elevated`、`border-subtle/default/strong`、`--jc-space-*`）。
  **非必要不自己写 DOM + 样式**：① 先查组件是否已覆盖；② 只差一点能力就给公共组件加**可选** prop（默认行为不变）；
  ③ 确实没有才页面内写纯布局，并在提交信息里说明原因。禁止复制公共组件改一份、禁止硬编码色值字号。
  完整清单与判定流程见 `docs/specs/manage-ui-spec.md`「强制约定（先读）」。
- **较大改动必写单测**（后端 `go test ./...`，前端 vitest），合并前本地测绿。
- **前端门禁必须 `pnpm run build`**（= `vue-tsc -p tsconfig.app.json --noEmit && vite build`），不能只跑裸 `vue-tsc --noEmit`：`tsconfig.app.json` 开了 `noUncheckedIndexedAccess` 等严格项，裸 tsc 用宽松配置会漏报（`map[k]` 实为 `T|undefined`）。
- **方案/架构设计存档到 `docs/`**，不要只留对话里。
- **凭据展示口径（唯一）**：凡是密钥/授权码/令牌类字段，实体上 `json:"-"` 硬隔离，管理端只回**中间脱敏掩码**
  `mask.Middle()`（`server/internal/platform/mask`，首 4 + … + 末 4，<12 字符整串 `••••`，空串 = 未配置）。
  不允许各写一份掩码实现、也不允许回传明文；写路径"留空 = 不修改已存值"（防掩码回显被误清空）。
- 任何重启线上服务的操作（`docker compose build/up` 等）前先征维护者同意。**采集无需手动暂停**：server 有 SIGTERM 优雅停机（HTTP 收尾 → 等采集协程退出，中断页记失败台账由补采/增量窗口自愈）。

## 构建脚本清单（新增或改动务必登记到这里）

> **约定**：任何新增/修改的构建、打包、发布脚本，都要在本节留一条（位置、用法、前置条件、产物去哪）。
> 目的是让后来的人（和 AI）不用读脚本源码就知道有什么、怎么用。

| 脚本 | 作用 | 前置 | 产物 |
|---|---|---|---|
| `scripts/build-android.sh` | 打安卓包（**单包**：Capacitor 壳 + 内嵌原生壳，启动按设备能力路由），目标 `all` / `web`（等价，`web` 为兼容别名） | JDK 17+、Android SDK、**正式签名密钥**（仓库外，见下） | `android/app/build/outputs/apk/<variant>/`，并复制一份到系统下载目录 |

> ⚠️ **2026-10-11 单包合并 + 2026-10-15 结构统一**：原 `tv/app` 已改造为宿主里的 `:tvshell` library，
> 与 Capacitor 壳打进同一个 APK（`art.jerocine.app`），由 `EntryRouterActivity` 按设备能力
> 路由到 `WebShellActivity` / `NativeShellActivity`。**`tv` 目标已取消**（传它会明确报错），
> 前端产物也**不随包发布**（WebShell 远程加载线上 SPA，包内只留占位页）。
> 要回到"两个独立 APK"需回退合并批次的提交，不是换个构建参数能切回来。
> 全部安卓代码现收敛在**顶层 `android/`** 一个 Gradle 工程；`web/android` 只是本地 junction
> （Capacitor 平台目录硬约定，不进 git，`scripts/cap-sync.sh` 缺失时自动补建），打 APK 不需要它。

`scripts/build-android.sh` 用法：

```bash
scripts/build-android.sh all                                   # 出单包（与 web 等价）
scripts/build-android.sh all --debug                           # debug 试用包，跳过密钥校验
scripts/build-android.sh all --keep-version                    # 故意重打同一个构建号（会给重复发版警告）
scripts/build-android.sh all -- -PwebVersionCode=1104          # `--` 之后原样透传给 gradle
```

- 产物命名：`Jerocine-TV-v<版本名>(<构建号>).apk`（单包后不再带 `-web`/`-native` 区分），
  debug 追加 `-debug`。例：`Jerocine-TV-v1.0.10(1108).apk`。构建号取 APK 产物目录
  `output-metadata.json` 里的 `versionCode`（gradle 生成的真实值），读不到才退回版本源文件。
- **打包后自动装 pad**：交付成功后 `maybe_adb_install` 检测 `adb devices`，有设备就对最新包执行一次
  `install -r`（成功打日志，无设备静默跳过）。注意 adb.exe 不认 `/d/...` 风格路径，
  脚本内已做 `cygpath -m` 转换 —— 手工装包时同理。
- **产物复制到哪 —— 系统真实「下载」目录**：优先 `JEROCINE_DOWNLOAD_DIR` 显式指定，
  否则按平台解析（Windows 读注册表"下载"位置，macOS/Linux 走 xdg / `~/Downloads`）。
  本机（WorkBuddy 沙箱）的注册表拦截/静默回退等环境坑见 Harness 私有仓备忘 —— 显式传
  `JEROCINE_DOWNLOAD_DIR=/d/Downloads` 即可（`build-android.sh` 已按本机注入）。
- **版本号唯一来源：`scripts/android-versions.properties`**（构建号统一千位编号 = 1000 + 迭代号）。
  合并后只有**一个包**（宿主 `android/app`），`android/app/build.gradle` 与 `android/tvshell/build.gradle.kts`
  都读同一组 **`web.*`** 键（`tvshell` 作为 library 与宿主同源，不再有自己的 `native.*` 版本号）；
  `scripts/build-android.sh` 也读它，**发新版只改这一个文件**，别在 `build.gradle` 里写死数字
  （否则产物名会和包内元数据对不上）。
  单次覆盖：`-PwebVersionCode=1042 -PwebVersionName=1.1.0`。
- **⚠️ 每次正式打包 versionCode 必须 +1**（versionName 可以不动；Android 只接受更大的
  versionCode，同号包装不上已装旧包的设备，也可能被分发渠道判为重复版本）。
  **这一步不用靠人记——脚本有闸门**：正式构建时脚本把 `web.versionCode` 与文件里的
  `served.web.versionCode` 水位线（= 已出过正式包的最大构建号）比较：
  - 当前号 **≤ 水位线** → 这一版已经发过包了 → **自动 +1、回写文件**，然后才构建；
  - 当前号 **> 水位线** → 手动改大了 → 尊重你的值，脚本不动（想提前占号直接改大即可）。
  交付成功后水位线才推进到本次实际构建号，**构建失败不推进**，所以重试仍是同一个号、不白烧号。
  `--keep-version` 关掉自动递增（重发同一版用）；`--` 之后用 `-PwebVersionCode=` 显式指定时
  也跳过递增。脚本自动改过版本源文件时会在结尾提醒提交它。
- **单包构建顺序（2026-10-15 简化）**：`gradlew assemble` 一步 —— **构建链不再跑 `cap sync`**（也不需要
  node 二进制 / @capacitor/cli / web/android junction；但 **web/node_modules 仍须在盘**——gradle 经
  `capacitor.settings.gradle` 从中引用 @capacitor/android 运行时，Capacitor 不发 Maven Central，
  npm 是唯一分发渠道）。APK 不携带前端产物（WebShell 远程加载线上 SPA），
  只带 `android/web-stub` 占位页，两条构建链彻底解耦。`cap sync` 的全部生成物（占位页 /
  `capacitor.config.json` / `capacitor.plugins.json` / `res/xml/config.xml` / cordova 兼容层）
  **已入库**，它们只在四种情况下才会变：升级 @capacitor/*、增删插件、改 `web/capacitor.config.ts`、
  改 `android/web-stub/` —— 届时手动跑 `bash scripts/cap-sync.sh` 并**提交 diff**。
  该脚本内建两道保险（踩过的坑，别"顺手简化"掉）：① `cap sync` 必须重定向 stdin（`< /dev/null`）——
  **stdin 非 TTY 时（脚本/CI/agent 里都是）它会在拷贝完成后读 stdin 一直阻塞**，全程无输出像卡死；
  ② sync 后把 `capacitor.settings.gradle` 里的 `../node_modules` 改写成 `../web/node_modules`
  （cap 按"工程在 web/ 下"生成相对路径，物理落顶层 `android/` 后 gradle 会断链报
  `:capacitor-android "No variants exist"`）。`build-android.sh` 只断言生成物在位（防误删/未提交）。
- **release 必须用正式密钥**，脚本找不到就报错退出（不静默降级成 debug 签名）。
  密钥不入库，也**刻意不从工程目录里读**——必须显式指定：目录里放好 `keystore.properties`
  （键名 `storePassword` / `keyAlias` / `keyPassword`）后用 `JEROCINE_KEY_DIR=<目录>` 指过去，
  或用 `JEROCINE_KEYSTORE` / `JEROCINE_STORE_PASSWORD` / `JEROCINE_KEY_ALIAS` / `JEROCINE_KEY_PASSWORD`
  逐项给。放仓库里靠 `.gitignore` 挡是单点防线（漏一条规则就泄漏），显式指定还能保证
  「找不到密钥」时永远报错，不会悄悄采用了别处遗留的一份。
- 只有**一个包**：证书 SHA-256 `0754fe8d…295b`，applicationId `art.jerocine.app`（Capacitor 壳 +
  内嵌原生壳，由 `EntryRouterActivity` 路由）。`art.jerocine.tv`（原独立 TV 包）**仅存在于已发出的旧包里**，
  合并后不再产出；单包与旧 TV 包 applicationId 不同，可并存安装、互不覆盖（覆盖升级旧 web 包
  只要同 applicationId + 更大 versionCode 即可）。
- 跨平台 macOS / Linux / **Windows 需 Git Bash**（PowerShell/cmd 跑不了 `.sh`）。

## ⚠️ 部署纪律（用户明确要求，2026-11-26）

**未经用户在本轮对话里明确说"部署/发版"，绝不执行任何部署动作**（`deploy-server.sh` / `deploy-web.sh` /
`deploy.sh server-deploy` / `docker restart` / 直接改线上数据都算）。理由：这两次我自行发版打断了用户正在验证的状态。

正确姿势：改完 → 跑门禁 → **只提交** → 报告"已提交、未上线，等指令"。
用户之前授权过一次发版，**不等于**授权下 N 次。

**2026-11-27 补强（我违反过一次，故加硬约束）**
- 每次部署前必须先在对话里列出「将部署的提交 + 涉及迁移」，**等用户当轮回复**；
  同一轮里已发布的后续改动、或"顺手再发一次"，都算未授权。
- 部署入口已加技术护栏（Harness 的 `deploy-server.sh` / `deploy-web.sh`）：
  不带 `JEROCINE_DEPLOY_CONFIRM=yes` 直接 `exit 2`，并把本次部署的提交写进
  `.deploy-audit.log`。也就是说"发版"必须是一次显式的、留痕的动作。

## 部署（Docker Compose）

- **从零部署 / 新机器上线**：先读 [`docs/部署指南.md`](./docs/部署指南.md)（前置条件、`.env` 配置清单、部署步骤、验证与排障）；本节只讲日常运维。
- **备选裸机部署**：目标机器禁装/不想装 Docker 时走 [`deploy/bare/`](./deploy/bare/README.md)——产物包与 `deploy/` 模式完全同源（同一 build 脚本、同一 `lib/web-release.sh` 发布语义），服务器侧换成 systemd + 原生 nginx/MySQL/Redis；改发布链/产物包布局时**两条模式要同步核对**。
- Docker 栈定义在 `deploy/docker-compose.yml`（service 名 `nginx`/`server`）：
  - `jerocine_nginx`：`web/Dockerfile`（nginx:1.27-alpine 托管 + 反代 /api；2026-10-22 起**只剩运行配方**，node 构建阶段已随树上现编译路径删除）。**静态目录是宿主机挂载**（compose `./data/html:/usr/share/nginx/html`）——镜像内**不 COPY dist/LICENSE**，前端产物由 `web-deploy` 写入挂载目录。
  - `jerocine_server`：后端。镜像只由 `server-deploy` 按产物包构建 `deploy/Dockerfile.runtime`（薄镜像：只 `COPY` 本机交叉编译好的二进制，容器内不编译；distroless **nonroot UID 65532**，无 shell，监听 3601 + 自带 `-healthcheck`）。compose 的 server 服务**刻意没有 build 段** —— 编译不上生产机。
  - `jerocine_mysql`、`jerocine_redis`。
- **部署命令**：只有一条发布路径 —— **本机构建产物包 → 上传 → 服务器解包落盘**（服务器不需要 Node/pnpm/Go，也不留 docker 构建缓存，产物包留档可重发/回滚）：

    ```bash
    # 前端
    bash scripts/build-web.sh            # 本机构建(注入 JC_BUILD_TS) + 布局断言 + tar.gz
    bash scripts/deploy-web.sh           # 构建 + SSH 上送 + 远端 ./deploy.sh web-deploy
    bash scripts/deploy-web.sh --pkg <tgz>   # 复用已构建好的包(跳过构建)

    # 后端
    bash scripts/build-server.sh         # 本机 CGO_ENABLED=0 交叉编译 + tar.gz(默认 linux/amd64)
    bash scripts/deploy-server.sh        # 编译 + 上传 + 远端 ./deploy.sh server-deploy

    # 弹幕服务 danmu-service（改 deploy/danmu/ 后；与 server 同哲学：本机 npm 产物，容器内不装）
    bash scripts/build-danmu.sh          # 本机 npm ci --omit=dev + 打包(含 tooling/ 自引导)
    bash scripts/deploy-danmu.sh         # 构建 + 上传 + 远端 ./deploy.sh danmu-deploy
    ```

    远端对应子命令（一般由上面的脚本调用，排障时可手动跑）：
    - `./deploy.sh web-deploy <pkg>`     # 解包前端包 → 同一套发布语义 → 留档 `data/packages/` → reload
    - `./deploy.sh server-deploy <pkg>`  # 解包后端包 → 自动迁移(包内 migrations, 幂等; 失败中止发布) → 构建 `Dockerfile.runtime` → `up -d --no-build server` → 等健康
    - `./deploy.sh danmu-deploy <pkg>`   # 解包 danmu 包 → 构建 `Dockerfile.danmu`(node:22-alpine 薄镜像) → `up -d --no-build danmu`（无迁移/无健康检查：不可用期间 Go 静默降级"暂无弹幕"）
  - **上送通道（`scripts/lib/upload-over-ssh.sh`，三份 deploy 共用）**：内置两条 `direct`（整包一条流）/ `chunk`（单流追加式断点续传），**不设 `JEROCINE_UPLOAD_MODE` 时自动选路**：沙箱内 `chunk` + 1MB 分段，其余 `direct`。`chunk`：远端写 `<包名>.<sha12>.jcpart`，每次连接前问远端已收字节、只补发剩余；断线/彻底停滞（默认 45s 零进度）自动重连接着传，**慢但一直在动不掐**（掐掉丢在途缓冲）；传满后**先在远端校验 sha256 再 `mv` 落位**（坏包绝不进正式路径）。禁止 scp 的红线不变。**外部通道扩展点**（2026-11-20，按需使用）：`JEROCINE_UPLOAD_EXTRA=<文件>[,<文件>]` 注册 `upload_channel_<名字>()` 与 `upload_auto_prefer <字节数>` —— 不改本文件就能按包体大小把大包路由到自己的中转（对象存储/私有仓库等）；外部通道回显的通道名未注册时忽略并走内置默认，自动选中的外部通道失败会回退 `direct|chunk` 重跑一次（显式指定 `JEROCINE_UPLOAD_MODE` 时不回退）。**内置为什么只有两条**：多一次连接就是纯开销，不该让所有使用者替少数慢链路付握手成本；**agent 命令沙箱是唯一例外**（单条命令流闸 ~1–2MB，超了连脚本一起 SIGTERM，直传必死且活不到回退那步）。单测：`deploy/tests/upload-over-ssh.test.sh`（假 ssh + 桩通道，覆盖自动选路/扩展点/回退/续传/分段/秒传/坏进度）。
  - **模式1 自包含（2026-10-22 起）**：`build-{server,web}.sh` 把施工工具（`deploy.sh` + `lib/` + `docker-compose.yml` + `Dockerfile.runtime` + `Dockerfile.nginx` + `nginx.conf`）打成产物包的 `tooling/`。服务器端 `*-deploy` 检测到它就同步到固定目录 `deploy/runtime/`（gitignored）并**以包内版本重新 exec 自身** —— 工具链与二进制同包同版，发布**不再 `git pull`、不要求服务器树最新、无 push 前置**（一次 clone 之后）。旧格式包（无 `tooling/`，回滚场景）走 legacy：`git pull --ff-only` + 树内执行；首次部署仍要 `git clone`。单测：`deploy/tests/tooling-selfcontain.test.sh`。
  - **应急 —— 服务器自行构建（不建议使用；编译会抢占线上内存/CPU，小内存机器可能 OOM 误伤 MySQL）**：
    树上没有第二套构建配方了，应急就是"让服务器当自己的 CI"——用容器跑同一份构建脚本产出同格式包，再走常规发布：
    ```bash
    cd <部署目录> && git pull   # 换成你自己的部署目录
    docker run --rm -v "$PWD:/src" -w /src -e GOPROXY=https://goproxy.cn,direct \
      golang:1.27-alpine bash scripts/build-server.sh          # 前端同理: node:20-alpine 跑 scripts/build-web.sh
    cd deploy && ./deploy.sh server-deploy deploy/pkg/jerocine-server-*.tar.gz
    ```
  - **`./deploy.sh nginx` 语义**：只重建 nginx 容器（树上手工改 `nginx.conf` 后的运维工具），**不产出前端文件** —— 前端更新一律走 `web-deploy`。`web-deploy`/`nginx` 在 `data/html` 未初始化时会**拒绝执行**（防把站点打成 404）。
  - **与本站无关的站点禁止写进 `nginx.conf`**（2026-11-05）：`nginx.conf` 是构建进镜像的，任何一次发布重建都会覆盖。别的自建服务（远程浏览器、dsh 等）一律放宿主机 `data/nginx/private/*.conf`（**不入库**，由私有仓 `JerocineHarness/deploy-config/nginx/` 同步，`scripts/sync-private-nginx.sh`），由 `nginx.conf` 末尾的 `include /etc/nginx/conf.d/private/*.conf;` 加载；compose 以 `:ro` 挂载该目录，通配 include 对空目录不报错。
  - **80 端口语义**：已映射宿主机，但容器内不做业务 —— `default_server` 只提供 `301 → https://$host$request_uri` 与 `GET /healthz`；其余 server 块**只 listen 443**。healthcheck 必须探 `/healthz`（探 `/` 会被 wget 跟随 301 到 `https://127.0.0.1/`，证书 CN 不匹配 → 永远 unhealthy）。
  - 脚本对 docker 无权限时自动回退 `sudo -n docker`；采集**无需手动暂停**（优雅停机自愈）。
  - **全新服务器**：`git clone` → 按部署指南配 `.env` → 用应急/本机方式产出前端包走 `web-deploy` 初始化挂载目录；否则 nginx 探活失败、站点 404。
  - 手工前端变更无意义：产物只能由 `web-deploy` 写进挂载目录；单独 `up -d --build --no-deps nginx` 只重建容器、**不发产物**（树内 `./deploy.sh nginx` 同）。
- **DB 迁移（golang-migrate）**：迁移文件与后端**同包同版**（`build-server.sh` 把 `server/migrations/` 打进产物包），`server-deploy` 解包后同步到 `deploy/data/migrations/` 并**自动 `up`**（幂等，无新迁移不动库；失败中止发布、线上保持旧版）。compose 一次性 `migrate` 服务挂载 `./data/migrations`（**不再读服务器 git 工作树**）；`server` `depends_on: migrate(service_completed_successfully)`。只单跑迁移不重启 api：`sudo docker compose up -d --force-recreate migrate`。
- **后端 Go 编译/测试**（可用容器跑）：
  `docker run --rm -v "$PWD/server":/src -w /src golang:1.27-alpine sh -c "go build ./... && go test ./internal/..."`
- **致命坑 — 权限**：`deploy/secrets/*.pem`(JWT key) 和 `deploy/apk/` 必须属 **65532:65532**（distroless nonroot UID），否则 jerocine_server 读不到 key / 写不了 APK 而崩。

## ⚠️ 部署后必清缓存（踩过坑；`deploy.sh` 已内置自动化）

后端 API 改动重建 jerocine_server 后，接口**仍返回旧数据**——因为两层缓存（`./deploy.sh` 每次部署后自动清，无需手工）：
1. **nginx proxy_cache**：`deploy/data/nginx/nginx.conf` 对 `/api` 开了 `proxy_cache api_cache; proxy_cache_valid 200 7d`。
   手工清：`sudo docker exec jerocine_nginx sh -c "rm -rf /var/cache/nginx/api/* && nginx -s reload"`
2. **Redis 应用层缓存**：`v1:movie:detail:<mid>` 等。手工清（`-a` 参数在 exec 链路易 NOAUTH，用 REDISCLI_AUTH）：
   `sudo docker exec -e REDISCLI_AUTH="$REDIS_PASSWORD" jerocine_redis redis-cli --no-auth-warning -n 0 FLUSHDB`

## SW 新版本提示（web，单一来源 `web/src/composables/usePwaUpdate.ts`）

前端 SW 是 `autoUpdate`（装好即接管），顶栏小徽标只是给"TV 壳常驻、没有下次导航"留的立即刷新出口。**铁律（2026-11-10 定稿）**：
- **是否提示只看构建号**：本页 `__APP_BUILD__` 与现抓 `index.html` 里的 `assets/<TS>/` 比对。`updatefound` 只当"去核对一次"的信号，**不得直接亮灯**——安装失败后浏览器下次导航会重试 install，无条件亮灯就是"同一个版本提示好几遍"。
- **探测失败不提示**（除非同时有 `updatefound` 硬证据，或 `reg.installing` 还在）：丢包链路上探测失败是常态，当"落后"处理只会随机误报。
- **只有"刷新一定拿得到新版"才可点**（2026-11-10 用户报障"点一下就消失、不知道到底好没好"）。可信来源只有两个：① 新 worker 已接管（`controllerchange`）；② 控制器本来就是最新、只是本页旧了（`reg.update()` 后没有任何 `installing`/`waiting`，见 `probeSwState`）。**其余一律"下载中"：徽标保持可见但不可点**，`title` 给百分比。原因是 `navigateFallback: '/index.html'` —— 旧 worker 控制页面时，刷新会被它用 precache 应答，拿回的还是旧页，点了纯属骗人。
- **"下载中可点 + 等 40s + 硬重置"那套已删**（`APPLY_WAIT_MS` / `waitForControllerChange` / `hardResetSw`）。它没有错，只是"允许下载中点"才需要它；现在下载中不可点，`applyUpdate` 只剩一次 `reload`。
- **刷新后要能接着看到进度**：内存态清零，但 `reg.installing` 是浏览器侧的真相 —— mount 时若还在装就 `resumeInFlight` 立刻亮灯续采，构建号比对随后决定要不要收（页面已最新就不该亮）。
- **核对时让 SW 真去比对**：页面侧抓 `index.html` 只比出版本差异、**不触发下载**，所以判定"可不可点"前要 `reg.update()` 一次（`probeSwState`）。
- **水位口径**：命中 `assets/<最新构建号>/` 的条目数 ÷ 缓存里**不属于**该目录的条目数（≈ 上一版清单规模）—— 刷新后接着算也准；拿不到构建号才退回"相对快照新出现的键"。**未就绪封顶 99%，满格只属于"可点"**；`installing.state === 'installed'` 顶到 0.99，`redundant` 收灯。
- **不做"同一构建号只提示一次"的去重了（2026-11-10 取消）**：显示与否完全由真实状态决定——页面确实旧就亮，亮灯时要么能点、要么在装；升级成功后构建号相同自然熄灭。去重原想压的"一个版本提示好几遍"，两个根因（`updatefound` 无条件亮灯、刷新无效）都已在前两轮修掉；留着它只会制造"刷新后仍落后却再也不给入口"（本次报障的同一条链）。
- **徽标是图标不是文字**（`components/base/PwaUpdateBadge.vue`）：标题旁 32px 圆按钮（TV 40px），**向上箭头**（`arrow-up`，不是循环的 `refresh`）两层叠放 + `clip-path` 按 `progress` 从下往上填充液面；文字只留在 `aria-label` / `title`。不可点时用 `aria-disabled`，**别用 `disabled` 属性** —— Chrome 上 disabled 按钮的 `title` 悬停提示不弹，用户就看不到"下到几成了"。
- **"是否已被控制"必须是可变状态（2026-11-10）**：不能拿 setup 时算一次的 `hadController` 常量当判据 —— 首访恒为 false，`checkForUpdate` 首句就 return，**首访整条会话（TV 壳常驻可达数天）不提示任何更新**。首访的第一次 `controllerchange` 是 `clientsClaim` 的初次接管，跳过这一次判定但把 `controlled` 置 true。另：`getRegistration()` 为空时要等 `navigator.serviceWorker.ready` 回填 `reg`（`attachUpdateFound` 幂等），否则首访那次注册完成后 `updatefound` 永远挂不上。
- **不要靠"提前注册"解决上面那条**：注册挂在 `window.load` 是 `injectRegister: 'inline'` 的固定模板（插件硬编码，没有配置项），**而且是刻意的** —— 提前会把 1.36MB precache 的 install 塞进首屏关键路径，窄链路上等于拿首屏换离线包。更新**感知**本来就不依赖注册（直接抓 `index.html` 比构建号），回访时的下载也不依赖（`getRegistration()` 已能拿到旧注册）。

## Android 工程版本控制

- `android/` 源码纳入 git。精细忽略：`build/`、`.gradle/`、`local.properties`、`capacitor-cordova-android-plugins/build/`、**`*.keystore`/`*.jks`/`keystore.properties`(发布密钥严禁 commit)**。
  **cap sync 生成物（`app/src/main/assets/public`、`capacitor.config.json`、`capacitor.plugins.json`、`res/xml/config.xml`、cordova 兼容层源码）2026-10-15 起全部入库**——新鲜 clone 直接能打 APK，不跑 cap sync。`web/android/`（junction）不入库。
- res 的 png 图标受仓库根 `*.png` 全局忽略影响，已在 `android/.gitignore` 用 `!` 强制跟踪（漏一个就编译不过）。
- **构建水位线回写（`scripts/android-versions.properties`）不单独提交**：跟近期功能改动一起提交即可（amend 进当前功能提交，或随下一个提交）—— 单独的水位线提交只会刷屏提交历史。
- **APK 构建**：见上文「构建脚本清单」的 `scripts/build-android.sh`（= 校验 cap sync 生成物在位 + `gradlew`，并强制校验正式签名；**不再跑 cap sync**）。手工兜底：`cd android && ./gradlew assembleDebug`（debug 无需密钥）。
- **原生播放器只有一个实现：`android/player-core`**（Java 库，与 `:app`、`:tvshell` 同在顶层 android/ 一个 Gradle 工程里 include，两壳不再自带播放器副本）。
  - 自定义 Media3 控件布局 `android/player-core/src/main/res/layout/exo_player_control_view.xml`（进度条下方一排[图标+2字]按钮），按钮绑定在 `PlayerDialogHelper.bindControlButtons()`，**不在** `PlayerActivity`。
  - 该模块**没有 AndroidManifest.xml**：`com.jerocine.player.PlayerActivity` 必须由各壳清单声明（两端都已声明），传参统一走 `PlayerActivity.EXTRA_*` 常量，别写字面量字符串。
  - **播放器资源只在 player-core 定义一份**：壳里出现同名 drawable/color/style 会**覆盖库资源**（改了 core 不生效），要改样式改 core，别在壳里复制副本。
  - **单包合并后 `android/player-core` 事实上的角色 = 「单包共享层」**（不只有播放器）：两壳共用的原生 UI 在 `com.jerocine.player.ui`（`JcDialog` / `JcDeviceDiagnostics` / `JcSettingsDrawer` / `GlassToast` / `BrandSplashView`），共用的契约与工具在 `com.jerocine.player.data`（注：2026-12-05 起视觉档位为 **FULL/LITE 两档**，判定在 `:shell-core` 的 `VisualTierResolver`，阈值 `MIN_SDK=24` / `MIN_MEMORY_GB=2`；旧文档中的档位分级已作废）（`ShellPrefs` = prefs 名与键名的唯一声明处、`ServerUrl` = 服务器地址归一与站内判定）。**加"两壳都要用"的东西时往这两个包放，别在壳里各写一份**；只有单个壳要的才留壳。依赖方向永远是 `:app → :tvshell → :player-core → :shell-core`，**库不得引用壳的类或资源**。`:shell-core`（2026-12-05 新增）是两壳共享的**非 UI 层**：数据/仓储（`com.jerocine.shell.data`）、视觉档位与动效策略（`motion`）、路由与壳策略（`router`）、埋点与崩溃（`telemetry`）、平台适配（`platform`）、纯逻辑 VM（`vm`）。两条硬边界：**R3** 反向依赖禁止（`:shell-core` 不得引用 `:player-core`/`:tvshell`/`:app`）；**R4** UI 与 Android 平台 API 只能在 `platform` 包（`ModuleBoundaryTest` 已拦下两次真实错误：包名 `ui/`、包位置 `settings/`）。模块名的 `player` 是历史包袱，按"共享层"理解即可（详见私仓 `JerocineHarness/docs/单包合并架构复盘与共性件组织方案-2026-10-12.md`）。
  - **进程级的东西放宿主 `:app`**（`com.jerocine.app`）：`JerocineApp`（唯一 Application）、`EntryRouterActivity`（唯一 launcher）、`DeviceProbe`（设备探针/壳路由）都在这里 —— 2026-10-12 从 `:tvshell` 迁来。`:app` 因此也 apply 了 Kotlin 插件（这两个类是 Kotlin），并自己声明 `io.coil-kt:coil`（`:tvshell` 里是 `implementation` 作用域、不会传递上来）。
  - **两壳显示的同一份文案/令牌不得各写一份**：账号行文案在 `JcSettingsDrawer.AccountInfo.loggedIn/loggedOut()` 定义一次；设备能力阈值在 `JcDeviceDiagnostics.MIN_*` 定义一次（`DeviceProbe` 用 `const val` 别名引用）；**颜色/尺寸设计令牌的唯一真源是 core 的 `res/values/colors.xml` + `res/values/dimens.xml`** —— 编程式构建 View 一律经 `col(resId)` / `dimenPx(resId)` 从资源解析（core 的 `JcSettingsDrawer`、web 壳的 `WebShellActivity` 都已收编，壳里不再存第二份 `GF_*` 十六进制）。⚠️ 工程开了 `android.nonTransitiveRClass=true`：**`:app` 的 Java/Kotlin 里引用库资源必须写全限定 `com.jerocine.player.R.color.*`**（`R.color.*` 只含本模块资源）；XML 里的 `@color/jc_*` 不受影响（走合并后的资源命名空间）。
  - **别把"刻意分叉"当冗余清掉**：`jc_tv_dialog_bg` / `jc_tv_toast_bg`（不透明实面，外壳外层用）与 core 的 `jc_dialog_bg` / `jc_toast_bg`（半透明玻璃，播放器内部用）**故意不同名不同值** —— 若同名，壳会覆盖库、把播放器一起改坏。
  - **播放器内的可见文案以"前端 web 播放器"为唯一基准**（`web/src/views/public/PlayView.vue`，ArtPlayer 那套；**不是** `android/app` 壳）。广告过滤角标即五态：`过滤未开启 / 该源无需过滤 / 服务端过滤中 / 未检出广告 / 已过滤 N 段广告`，文案与色调由纯逻辑 `AdFilterStatus` 给出（+2 个 Android 特有态 `过滤未生效 / 过滤失败`），壳层只做 `Tone → drawable` 映射（`jc_badge_dot_{ok,idle,busy}`）。**过滤关掉时不隐藏**（显示"过滤未开启"），只有尚无片源才隐藏 —— 历史上的"开了才显示"会让用户以为功能不存在。改文案两端同步，另有单测锁定优先级。
  - **遥控器按键约定**：`MENU/INFO` = **唤出/收起上下操作栏**（不再弹"播放控制"弹窗 —— 原弹窗里的倍速/选集/换源/过滤/跳过/退出底栏都有按钮，弹窗已删除）；`BACK` = 面板开着先收面板，否则 2s 内双击退出；面板隐藏时 ←→=快进退、↑↓=上/下一集（需再按一次确认）、OK=播/暂。
  - **底栏按钮即全部播放控制**：上集 / 下集 / 选集 / 倍速 / 换源 / **中转** / **过滤** / 跳过 / 退出。加按钮改 `exo_player_control_view.xml` + `PlayerDialogHelper.bindControlButtons`，新增状态往 `PlayerSession.Host` 加渲染出口（别让 helper 直接摸 View）。
  - **两个开关类按钮（中转 / 过滤）的显示约定**：文案**恒定不变**（就叫「中转」「过滤」，不写"切到X"、不写"过滤 开/关"），文字**不随开关变色**（`jc_ctl_btn_text.xml` 只保留 focused/pressed 分支）；开/关状态一律由**左上角状态点**表达（绿=开 `jc_status_dot_on`、灰=关 `jc_status_dot_off`）。实现上这两个按钮各套一层 `FrameLayout`、点作为兄弟 View 叠在 `top|start` —— 不能用 compound drawable 拼点（`JcPlayerCtlBtn` 的 `drawableTint` 会把整块染成单色、绿点一起被染掉）。**改这两个按钮的文案/配色前先看这条**。
  - **线路（直连 / 中转）**：默认 **关** = 不包代理 —— 清单由设备自己抓 + 端侧混合过滤（见下条"广告过滤"）；开关态持久化在 `PlayerNetworkModeHelper`（prefs `network_relay_enabled`）。开 = 清单包 `/m3u8/proxy` 且 `proxyMedia=1`，分片也经服务器转发，可绕开直连受限的源、代价是更耗带宽（服务端抓不到的源无法中转，`canSwitchNetworkMode` 直接拦下）。**自愈与开关分属两套状态，别合并**：直连失败（CDN 地域封锁/证书链异常）→ 自动把**那一集**标进 `forceRelayIdx`（`PlayerSession` 里的单集自愈，不落盘、不动开关、不改变状态点），中转再失败则标 `forceRawIdx` 回退原始地址（保能播、牺牲过滤）；`isRelay(idx)` = 用户开关 `relayOn` **或** 本集自愈标记，取反仍优先 `forceRawIdx`。顶部曾有常驻 `network_mode_badge`（直连/中转），**已删**（状态统一由底栏按钮的状态点表达）。

## Android APK（Capacitor 壳）

- APK 以**远程加载**站点 URL 运行（不是本地 capacitor:// 资源），见 `android/app` 主 Activity 的 `loadUrl(...)`。因此：
  - **前端改动部署线上即对 APK 生效**（APK 清缓存重启即可），无需重打 APK。
  - **`window.Capacitor` 不会注入**（远程页）→ 壳在 pause/resume `eval("window.Capacitor.triggerEvent(...)")` 会报 undefined。已用 `src/utils/capacitorShim.ts` 垫片兜底；生产(release)包 `onConsoleMessage` 不再弹 Toast。
- 断网兜底在**原生层** `WebShellActivity`（`showOfflineOverlay`；原 `MainActivity` 已按路由拆分更名），Web 层兜底覆盖不到纯断网。
- 视频：APK 内有**原生 ExoPlayer 全屏播放器**（`android/player-core` 的 `PlayerActivity` + 壳侧 `JerocineBridge` + 前端 `jerocineNative.ts`），`isNative()` 时 `PlayView` 派发给原生、不渲染网页播放器（ArtPlayer）。
- **⚠️ 原生播放派发有 3 个入口，配置必须同步**（踩过：只 PlayView 带 `proxyBase`，另两条漏，致原生端侧过滤"代理地址未传"不触发）：
  1. `router/index.ts` beforeEach 守卫——**APK 上进 `/play` 会被它拦截**（拉 detail → 直接 `jerocine.playPlaylist` → 重定向 `/filmDetail`），**PlayView 在原生上根本不挂载**（其内的 playPlaylist 派发=原生死代码）。收藏/外链/历史进入走这里。
  2. `FilmDetailView.gotoPlay`——详情页"立即播放/继续观看"直跳原生，**不走 `/play` 路由**。
  3. `PlayView.applyCurrentEpisodeToPlayer`——仅 **web** 端有效（原生被 #1 拦截）。
  改 `jerocine.playPlaylist` 入参（`proxyBase`/`skipIntroSec`/`skipOutroSec`/历史 `record`）**必须 #1#2#3 同步**，否则不同入口行为不一致。`proxyBase` 统一用 `jerocineNative.ts` 的 `absApiBase()`。注：原生 **不读 `cfg.adFilter`**（用自身 `PREF_AD_FILTER`，默认开）。
- **广告过滤 — 端侧本地过滤是唯一路径（⚠️ 2026-10-29 起 commit 69d9efb，下线决定/文档标注日为 2026-10-28：服务端过滤/代理/中转链路全线下线，下述"两条链路/选路阶梯"已成为历史）**：
  **现状**：设备自己抓 m3u8 → 媒体列表用 `M3u8FilterCore`（Go 内核 Kotlin 移植）**纯本地**绝对化+剔广告（`PlayerAdFilterHelper.filterLocallyFirst`；内核异常兜底=返回原始清单不阻塞播放），无服务端回退；web `PlayView.filterPlaylistChain` 同为纯本地实现（抓取失败 → 原始直链，不过滤保能播）。`FilterPlaylistParser` 对 **master 和媒体表都解析**（Media3 每张表都解析），但 **master 层免过滤直通**（`PlayerUrls.hasMediaSegments`：无 `#EXTINF` 即无分片可剔，URI 绝对化 ExoPlayer 本来就会做 ⇒ 2026-10-19 起 master-direct；web 同款——master 层只做 `new URL(child, cur)` 绝对化后下钻，**媒体列表才过滤**）。
  **已随 2026-10-29（commit 69d9efb）下线删除（历史，勿再引用）**：服务端 `/v1/m3u8/filter`、`/v1/m3u8/proxy`（服务器现只剩探速 `sample-m3u8`）；两条链路与选路阶梯（`PlayerUrls.buildPlayableUrl`、`PlayerAdFilterHelper.escalateToProxy`、`forceProxyIdx`/`forceRawIdx`、`sourcePreferProxy` 粘性偏好）；`proxyUsable`/play 接口 `adFilterOk` 硬闸（web `nativePlay.ts` 与 TV `Models.PlaySource` 透传链同删）；中转开关与底栏「中转」按钮（位置由「本地⇄在线」`btn_local_toggle` 接替）；`WebSettingsContract.filterMode/relayCache`（web `useWebSettings` 白名单拒收旧键）。**为什么唯一路径放在端侧（2026-09-24 论证，仍成立）**：源站按 IP 拒机房 —— 实测同一 URL 服务端 500（bf=404、U酷=403、**360=连接超时 11~15s**）而设备侧 200；**能回源的源也不快**（0.6~9s）。旧"服务端代理优先"等于每次起播白等一跳，且服务端抓不到的源**永远过滤不了**。
  **web 层一律把原始地址交给原生**：`sources_json` 不预包装任何代理/过滤形态，过滤与否由原生自己决定。
  **端侧预取 `PlayerPrefetchHelper`（2026-09-24；2026-10-19 起只对媒体列表过滤；2026-10-29 起全程无服务端往返）**—— 端侧过滤的隐性成本是切集要在过滤窗口白等一趟媒体列表过滤（master 层已免），单次 1.4s（小清单）~5.1s（979 段）。故**进入片尾窗口时**在后台单线程（`jc-prefetch`）**预取下一集**：GET 原始清单（UA 与播放侧一致 `Jerocine/1.0 (Android TV)`，源站可能按 UA 给不同表）→ 媒体列表本地 `M3u8FilterCore` 过滤（master 免过滤但**照写缓存=原始字节**，纯粹让 60s 节流记账工作；播放路径 master-direct 不查缓存）→ 写 `PlayerSession.prefetched`（缓存放 Session 是因为 `PlayerPrefetchHelper` 写、`PlayerAdFilterHelper` 读，两 helper 不能互相引用），并**下钻一层把子表一并预热**（`PlayerUrls.childPlaylistUrls` ≤3 个；子表地址 `PlayerUrls.absolutize` 端侧解析，失败跳过该子表=退化为切集现过滤）。`FilterPlaylistParser` 对媒体列表先 `takePrefetched(uri)`，命中直接用（跳过过滤，但**仍会更新 `filterAttempted`/`pendingFilteredCount`**）。
  只预取"下一集确实走端侧过滤"的情形（`canPrefetch`：过滤开 + 非 bypass 模式 + 下一集是 m3u8 + 非本地集；**直播恒 false**——冻结滑窗里预取只空转烧请求）。**触发只有一处**：`progressTick`（5s）里 `remaining <= skipOutroMs + 60s` → `schedule()`，与 web 的 `remaining <= outro + PREFETCH_LEAD_S(60)` 同条件；`schedule()` 内用"结果年龄 < 60s 就返回"节流，所以调用方可以 5s 无脑调一次。**刻意不做"起播就预取下一集"**（用户 2026-09-25 拍板）：预取 TTL 只有 10min，而一集 30~45min ⇒ 起播那份到切集时必然过期、对自动连播是白做，唯一能覆盖的"10min 内手动按下一集"窗口太窄；宁可只保留"切集前那一刻一定新鲜"的这一路。失效：`loadPlaylistIntoPlayer` 里 `invalidatePrefetch()`（换片/换源/开关切换；**切集不走装载路径**，所以缓存能活过切集）。另有 TTL 10min、上限 8 条、`prefetchGen` 代际（在途任务换片后写回被丢弃）、`onDestroy` `shutdown()`。预取失败静默 —— 切集时按原路径再付一次全价，不改变行为。**web 播放页的预取（`PlayView.prefetchNextEpisode`）**：自动连播开启时跑完整 `filterPlaylistChain` 把下一集过滤文本存本地 `filteredTextCache`（TTL 10min，离开播放页清空）⇒ 自动切集时缓存命中、过滤窗口归零。
- 本地联调：APK「连按4次返回→改服务器地址」可填 `http://<电脑IP>:3600` 连本地 dev（`JEROCINE_DEV_PROXY=<后端站点> pnpm dev --host`）。
- **壳路由（`EntryRouterActivity` → `DeviceProbe`）两条契约**（2026-10-12 真机暴露的两个缺陷，都表现为"用户怎么选都进原生壳"）：
  - **`ShellPrefs.KEY_SHELL_MODE` 的值域是小写** `auto` / `web` / `native`（写入端：`JcSettingsDrawer.cycleShellMode` 与 web 壳 WebView 不可恢复时的降级 `ServerNavigationWebViewClient`）。**读取端一律做大小写归一**（`DeviceProbe.readUserMode`、`JcSettingsDrawer.shellModeLabel/nextShellMode` 都归过一）—— 曾因写入小写、读取只认枚举大写名 `WEB/NATIVE`，用户选「Web」/「原生」被静默忽略；大写值还会让标签显示「自动」而点一下跳错方向。
  - **"能不能跑 Web 壳"的判定只有一份**：阈值在 `JcDeviceDiagnostics.MIN_SDK/MIN_WEBVIEW_MAJOR/MIN_MEMORY_GB`，WebView 内核探测走 `JcDeviceDiagnostics.webViewMajorOrZero(ctx)`（`WebView.getCurrentWebViewPackage`，API 26+，**不构造 WebView**、任意线程可调），`DeviceProbe` 引用它们。**别在探针里另写一份取数**：曾因自己反射已废弃的 `getCurrentWebViewPackageName()` 取不到值、被 catch 吞掉后恒返回 0 → 达标设备（Chrome 150 / 7.3GB / API 37）永远进原生壳，且**无日志无报错**。诊断页结论与路由结论必须同源。
  - **WebView 门槛现值 61**（2026-10-15 起，原 87）：web 前端有低版本兼容打包（`vite.config.ts` 的 plugin-legacy chrome61 + `build.target es2018` + SW 运行时 `jc-assets`），61~86 的老 WebView 能跑 web 壳。**硬地板 Chrome 49** —— Vue 3 响应式依赖 Proxy 无法 polyfill，低于 49 谁来打包都无解。改门槛只动 `MIN_WEBVIEW_MAJOR` 一处，别在探针/文档里抄数字。⚠️ `jc-assets` 缓存策略 **2026-11-02 起为 NetworkFirst**（3s 网络超时回退缓存；原 CacheFirst 在弱网/离线时会把失败响应写进 Cache 抛 `Failed to execute 'put' on 'Cache'`，见 vite.config.ts runtimeCaching 注释）—— 不要改回 CacheFirst，也别按旧文档复述。
- **Web 端播放设置单一数据源 = `web/src/composables/useWebSettings.ts`（2026-10-18）**：广告过滤(`jc-ad-filter`)/过滤取源方式(`jc-filter-mode`: client=端侧取源**默认** / server=云端取源)/全量中转(`jc-relay-cache`)/自动连播(`jerocine:autoPlayNext`)。三处读写同一份 localStorage：`/settings` 配置页（`SettingsView.vue`，2026-10-10 删过、18 日按新需求重建）、PlayView、安卓设置抽屉（web 壳经 `window.__jcConfig` 钩子，快照格式 `k=v;k=v` 与 player-core `WebSettingsContract` 一一对应 —— **改快照格式两端必须同步**）。web 壳抽屉「播放」组全走这份（原生 prefs 的 `ad_filter_enabled` 在 web 壳无消费者，已不再展示）；原生壳抽屉仍走 `PlayerAdFilterHelper`。web 的下一集预取两种取源模式都跑（client=过滤文本入本地缓存，server=预热服务端过滤缓存）。
- **普通缓冲的「缓冲中 x%」toast 已下线（2026-10-18 用户要求）**：STATE_BUFFERING 一律只露 spinner（loading 态，`buffer_spinner`）；起播/切集过滤窗口显示「正在准备视频 · 广告过滤中」（`isFilteringWindow`；**装载即 `markEpisodeSwitching()`** —— setMediaItems 首次装载不触发 onMediaItemTransition，冷启动起播的过滤窗口此前恒判 false，已修）。百分比只保留在主动「缓存缓冲」（`BufferPrefetcher` 自带「缓存缓冲 x%」进度 toast），`PlayerBufferToastPolicy` 已删。

## 安卓构建与门禁（2026-12-05 起）

- 构建/单测统一 `GRADLE_USER_HOME=C:/Users/kilim/.gradle` + `--offline`；`:app:assembleDebug` 必跑。
- 依赖上限与三模块一致版本由 `android/gradle/depcaps.gradle` 的 `checkDepCaps` 守；desugar 在 `:app`/`:tvshell`/`:player-core` 三处为 `2.1.5`。
- 门禁脚本在私仓 `JerocineHarness/scripts/`（出包 `build-android.sh` 的 9 片段），坐标仍以 `scripts/android-versions.properties` 为准；**水位线回写不单独提交**。
- API 24+ 误用由 `Api24MethodGuardTest` 守；模块边界由 `:shell-core` 的 `ModuleBoundaryTest` 守（R3/R4/R8）。

## 播放器弹窗 / 控制面板铁律（player-core，2026-10-09）

设计文档：`docs/播放器通用弹窗组件设计-JcDialog-2026-10-09.md`（在 Harness 私有仓 docs/）。

- **新增弹窗一律走 `com.jerocine.player.ui.JcDialog`**（`list` / `message` / `custom` 三入口同一个 builder），**禁止再手写 `AlertDialog.Builder`**。`checkable(bool)` 控制左侧圆圈有无；条目 `JcDialogItem.tag` 有无控制右侧灰标显隐（合并了单选/带tag单选/普通列表三种形态）；按钮可选、文案可传参（默认「确定/取消」）；80% 屏高上限组件自管。
- **版式 token 唯一定义处** = `jc_dialog_frame.xml` / `jc_dialog_row.xml` / `JcDialogBtn`（标题 17sp bold + padTop/padBottom 16dp、主文字与按钮 15sp、tag 13sp、行高 36dp、圆圈 16dp、无按钮时内容区补 16dp 底距）。改观感只动这三处，**业务代码禁止散写字号/间距**。
- 自定义 View 内容（如跳过设置面板）想与标题左对齐，用 `JcDialog.contentPaddingX(ctx)`（解析 dialogPreferredPadding），别硬编码 24dp。
- 控制面板自动收起策略 = `PlayerAutoHidePolicy`（**暂停/缓冲中不主动消失**，播放中 3s 自动收），由 `PlayerActivity.updateControllerAutoHide()` 落地。别绕开它直接 `setControllerShowTimeoutMs`。
- ⚠️ **主题 style 禁止挂无前缀 appcompat attr**（`listChoiceIndicatorSingle` / `listPreferredItemHeightSmall` 等）：库单独编译不报错，壳层 `:app` 资源链接时才炸 `attr not found`（实测 1081 打包失败）。圆圈/行高覆盖一律用 `android:` 前缀属性。
- ⚠️ **布局里禁止写 `?attr/<appcompat 属性>`**（如 `?attr/dialogPreferredPadding`）：弹窗布局由 **Activity 的 inflater** 解析，而原生壳主题 `Theme.JerocineTV` 继承 `android:Theme.Material.NoActionBar`（**非 AppCompat**）→ 解析不到该属性 → `TextView`/`View` 构造直接抛 `UnsupportedOperationException: Failed to resolve attribute at index N`，**点开即崩**（2026-10-12 真机实测：原生壳里「设备诊断」「服务器地址」「检查更新」三个入口全崩；web 壳/播放器主题恰好是 AppCompat 系所以一直没暴露）。要主题属性就在**代码里** `resolveAttribute(...)` 取值 —— `JcDialog.contentPaddingX(ctx)` 就是这个范式（带 24dp 兜底），界面内边距一律用它，别在 XML 里引 appcompat attr。**改任何两壳共用的布局后，务必在原生壳里也点一遍**（只有它主题不是 AppCompat）。

## Web CSS 层叠约定（2026-11-06 三次踩坑后固化）

**加载顺序**：`virtual:uno.css` → `reset` → `theme.css` → `tv-cards` → `auth-tv` → `compat`
→（组件 `<style>` 随各自 chunk 注入，**最晚**）。同特异性下「后者胜」，由此定三条硬约定：

1. **theme.css 里凡会被 UnoCSS 工具类使用的属性（`position` / `outline` / `box-shadow` / `overflow` 等），一律用 `:where()` 包一层**（特异性归零，让工具类优先）。
   反例事故①：`.jc-hotarea { position: relative }` 压掉 `.absolute` → 卡角删除钮漂到左下 / 被裁掉。
2. **组件样式会压过 theme.css 的通用类** ⇒ 组件内不要再写「否定型」规则。
   反例事故②：`.jc-source-tabs::-webkit-scrollbar { display: none }` 把 `.jc-scrollauto` 的「滚动显形」盖掉 → 滚动条永远看不见。
3. **聚焦样式分两处，且「蓝框」有两个来源**：全局 `:focus-visible { outline: 青 }` 只服务键盘可达性；表单控件统由 `.jc-field` 接管 —— 必须**同时**清 `outline` **和** `box-shadow`（`focus:shadow-focus` 是青色的 `--jc-shadow-focus-ring` 3px 环），只留 `--jc-border-ctrl-focus`（品牌紫）描边。
   反例事故③：只杀 outline 不杀 shadow → 蓝框照旧。

**防呆**：`web/src/assets/styles/style-guards.spec.ts` 对以上不变量做静态断言，改坏即红。

## TV / WebView 已知约束

- TV 焦点环是 `box-shadow`/`outline`，会被祖先 `overflow:hidden/auto/clip` 上下裁切；横滚行/tab 条需留纵向 padding 或用 outline。
- TV 下 `overflow-x:hidden` 会被 CSS 规范强制把另一轴 `overflow-y` 变 `auto` → 造成嵌套滚动容器、Router `scrollBehavior{top:0}` 滚错对象。统一用 `overflow-x:clip`。
- **TV 字号阶梯的唯一定义处 = `web/src/assets/styles/theme.css` 里的 `[data-mode="tv"]` 块**（语义约定 `hero/3xl/2xl/xl/lg/md/base/sm/xs/badge` 就写在块内注释里；新增样式对号入座，别在组件里硬编码字号 —— 海报角标统一用 `--jc-fs-badge`）。真机 WebView CSS 视口因 dpr 常被压到 ~960 ⇒ **CSS 值 ×2 ＝ 物理像素**，10-foot 可读下限约 24 物理 px。2026-09-23 按用户反馈把整条阶梯**降了一档**（原值偏大：区块标题 28px 级、角标 14px 级）。
- **`overflow:hidden` 会把元素变成滚动容器**（即便无滚动条）→ 遥控器聚焦其内元素时浏览器 `scrollIntoView` 会**滚动该容器**，导致这块（如详情页 hero 海报+文字，因 `inset:-40px` 模糊背景使可滚区大于可视框）整体偏移。要裁溢出又不想被聚焦滚动，用 **`overflow:clip`**。
- **空间导航**（`useSpatialNavigation.ts` `findNearest`）：方向键策略=**「最近一行/列优先（主轴 band 内归一排），排内再按副轴对齐」**。曾用"主轴+0.5×副轴"打分，致"上一行只有偏侧按钮时被更远的对齐行抢走、上一行被跳过"。
