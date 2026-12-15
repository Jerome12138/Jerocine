# Jerocine — 项目协作说明 (CLAUDE.md)

在线观影站。前端 `web/`（Vue3 + Vite + TS + Pinia + UnoCSS，**只服务桌面 / 移动浏览器与管理端**），后端 `server/`（Go/Gin + GORM + go-redis），`deploy/` 为 Docker Compose 部署；安卓端是**纯原生单包 APK**（Kotlin/Java + ExoPlayer，**不含 WebView / Web 壳**，不远程加载线上站点）。

## ⚠️ 安卓播放器架构事实（agent 先读，勿混淆）

- **安卓端是纯原生**：界面与播放器全在 `android/tvshell`（原生 UI）+ `android/player-core`（ExoPlayer/Media3）里，
  **web 前端不在安卓端运行**（没有 WebView、没有 Capacitor、APK 不加载线上站点）。
- `web/src/views/public/PlayView.vue`（ArtPlayer）只给**浏览器**用；改前端样式/行为不会影响安卓端观感，
  改安卓播放器也不影响 web 播放页 —— 两端各自独立。
- **两端之间没有任何 JS bridge**：`jerocineNative` / `nativePlay` / `nativeLive` / `useNativeAuth` /
  `window.__jcConfig` / `window.__jcAuth` 已随 Web 壳一并删除。历史、跳过设置、播放设置各端各存一份。
- 做播放器相关功能时：安卓进 `android/player-core`（共享层）与 `android/tvshell`（壳 UI）；web 进 `PlayView.vue`。
  详细机制见下文「Android APK（单一原生壳）」小节。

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
| `scripts/build-android.sh` | 打安卓包（**单包纯原生**：宿主 `:app` + `:tvshell` + `:player-core` + `:shell-core`），目标 `all` / `web`（等价，`web` 为历史别名） | JDK 17+、Android SDK、**正式签名密钥**（仓库外，见下） | `android/app/build/outputs/apk/<variant>/`，并复制一份到系统下载目录 |

> ⚠️ **2026-12-14 起：Web 壳已彻底删除，安卓端只剩一套原生实现**。APK（`art.jerocine.app`）里
> 只有原生壳：`EntryRouterActivity`（无 UI 的 launcher 转发页）→ `NativeShellActivity`，
> 不再按设备能力选壳，也没有 Capacitor / Cordova / WebView，包内**不含任何前端产物**。
> **`tv` 目标已取消**（传它会明确报错），`web` 目标仅作历史别名与 `all` 等价。
> 全部安卓代码收敛在**顶层 `android/`** 一个 Gradle 工程；构建**不需要** `web/node_modules`，
> 不需要 `web/android` junction，也没有 `cap sync` 步骤。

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
- **构建顺序**：`gradlew assemble` 一步，与 web 构建**完全解耦** —— 不跑 `cap sync`、不读 `web/node_modules`、
  不需要 `@capacitor/cli`。旧的 Capacitor 生成物（`capacitor.config.json` / `capacitor.plugins.json` /
  `res/xml/config.xml` / cordova 兼容层 / `android/web-stub/` 占位页 / `web/android` junction）与
  `scripts/cap-sync.sh` 已全部删除，**不要再按旧文档去找它们**。
- **release 必须用正式密钥**，脚本找不到就报错退出（不静默降级成 debug 签名）。
  密钥不入库，也**刻意不从工程目录里读**——必须显式指定：目录里放好 `keystore.properties`
  （键名 `storePassword` / `keyAlias` / `keyPassword`）后用 `JEROCINE_KEY_DIR=<目录>` 指过去，
  或用 `JEROCINE_KEYSTORE` / `JEROCINE_STORE_PASSWORD` / `JEROCINE_KEY_ALIAS` / `JEROCINE_KEY_PASSWORD`
  逐项给。放仓库里靠 `.gitignore` 挡是单点防线（漏一条规则就泄漏），显式指定还能保证
  「找不到密钥」时永远报错，不会悄悄采用了别处遗留的一份。
- 只有**一个包**：证书 SHA-256 `0754fe8d…295b`，applicationId `art.jerocine.app`（纯原生壳）。
  `art.jerocine.tv`（原独立 TV 包）**仅存在于已发出的旧包里**，合并后不再产出；单包与旧包
  applicationId 不同，可并存安装、互不覆盖（覆盖升级旧包只要同 applicationId + 更大 versionCode）。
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

- `android/` 源码纳入 git。精细忽略：`build/`、`.gradle/`、`local.properties`、**`*.keystore`/`*.jks`/`keystore.properties`(发布密钥严禁 commit)**。
- res 的 png 图标受仓库根 `*.png` 全局忽略影响，已在 `android/.gitignore` 用 `!` 强制跟踪（漏一个就编译不过）。
- **构建水位线回写（`scripts/android-versions.properties`）不单独提交**：跟近期功能改动一起提交即可（amend 进当前功能提交，或随下一个提交）—— 单独的水位线提交只会刷屏提交历史。
- **APK 构建**：见上文「构建脚本清单」的 `scripts/build-android.sh`（= 构建号闸门 + `gradlew` + 强制校验正式签名）。手工兜底：`cd android && ./gradlew assembleDebug`（debug 无需密钥）。
- **原生播放器只有一个实现：`android/player-core`**（Java 库，与 `:app`、`:tvshell`、`:shell-core` 同在顶层 android/ 一个 Gradle 工程里 include；壳里不带播放器副本）。
  - 自定义 Media3 控件布局 `android/player-core/src/main/res/layout/exo_player_control_view.xml`（进度条下方一排[图标+2字]按钮），按钮绑定在 `PlayerDialogHelper.bindControlButtons()`，**不在** `PlayerActivity`。
  - 该模块**没有 AndroidManifest.xml**：`com.jerocine.player.PlayerActivity` 必须由壳清单（`:app` / `:tvshell`）声明，传参统一走 `PlayerActivity.EXTRA_*` 常量，别写字面量字符串。
  - **播放器资源只在 player-core 定义一份**：壳里出现同名 drawable/color/style 会**覆盖库资源**（改了 core 不生效），要改样式改 core，别在壳里复制副本。
  - **`android/player-core` 事实上的角色 = 「共享层」**（不只有播放器）：原生 UI 件在 `com.jerocine.player.ui`（`JcDialog` / `JcDeviceDiagnostics` / `JcSettingsDrawer` / `GlassToast` / `BrandSplashView`），共用的契约与工具在 `com.jerocine.player.data`（注：2026-12-05 起视觉档位为 **FULL/LITE 两档**，判定在 `:shell-core` 的 `VisualTierResolver`，阈值 `MIN_SDK=24` / `MIN_MEMORY_GB=2`；旧文档中的档位分级已作废）（`ShellPrefs` = prefs 名与键名的唯一声明处、`ServerUrl` = 服务器地址归一与站内判定）。**能被多处复用的东西往这两个包放，别在壳里各写一份**；只有壳内要的才留壳。依赖方向永远是 `:app → :tvshell → :player-core → :shell-core`，**库不得引用壳的类或资源**。`:shell-core`（2026-12-05 新增）是**非 UI 层**：数据/仓储（`com.jerocine.shell.data`）、视觉档位与动效策略（`motion`）、集身份（`epid`）、播放态（`playback`）、设置（`settings`）、自升级判定（`update`）、埋点与崩溃（`telemetry`）、平台适配（`platform`）、纯逻辑 VM（`vm`）。壳路由/壳策略包（`router`）已随 Web 壳删除。两条硬边界：**R3** 反向依赖禁止（`:shell-core` 不得引用 `:player-core`/`:tvshell`/`:app`）；**R4** UI 与 Android 平台 API 只能在 `platform` 包（`ModuleBoundaryTest` 已拦下两次真实错误：包名 `ui/`、包位置 `settings/`）。模块名的 `player` 是历史包袱，按"共享层"理解即可（详见私仓 `JerocineHarness/docs/单包合并架构复盘与共性件组织方案-2026-10-12.md`）。
  - **进程级的东西放宿主 `:app`**（`com.jerocine.app`）：`JerocineApp`（唯一 Application）与 `EntryRouterActivity`（唯一 launcher，只做无 UI 转发）都在这里。`:app` 因此也 apply 了 Kotlin 插件（这两个类是 Kotlin），并自己声明 `io.coil-kt:coil`（`:tvshell` 里是 `implementation` 作用域、不会传递上来）。
  - **同一份文案/令牌不得各写一份**：账号行文案在 `JcSettingsDrawer.AccountInfo.loggedIn/loggedOut()` 定义一次；视觉档位阈值在 `:shell-core` 的 `VisualTierResolver` 定义一次（`JcDeviceDiagnostics.MIN_*` 是其诊断侧同源引用）；**颜色/尺寸设计令牌的唯一真源是 core 的 `res/values/colors.xml` + `res/values/dimens.xml`** —— 编程式构建 View 一律经 `col(resId)` / `dimenPx(resId)` 从资源解析（core 的 `JcSettingsDrawer` 已收编，壳里不再存第二份十六进制）。⚠️ 工程开了 `android.nonTransitiveRClass=true`：**`:app` 的 Java/Kotlin 里引用库资源必须写全限定 `com.jerocine.player.R.color.*`**（`R.color.*` 只含本模块资源）；XML 里的 `@color/jc_*` 不受影响（走合并后的资源命名空间）。
  - **别把"刻意分叉"当冗余清掉**：`jc_tv_dialog_bg` / `jc_tv_toast_bg`（不透明实面，外壳外层用）与 core 的 `jc_dialog_bg` / `jc_toast_bg`（半透明玻璃，播放器内部用）**故意不同名不同值** —— 若同名，壳会覆盖库、把播放器一起改坏。
  - **播放器内的可见文案以"前端 web 播放器"为唯一基准**（`web/src/views/public/PlayView.vue`，ArtPlayer 那套；**不是** `android/app` 壳）。广告过滤角标即五态：`过滤未开启 / 该源无需过滤 / 服务端过滤中 / 未检出广告 / 已过滤 N 段广告`，文案与色调由纯逻辑 `AdFilterStatus` 给出（+2 个 Android 特有态 `过滤未生效 / 过滤失败`），壳层只做 `Tone → drawable` 映射（`jc_badge_dot_{ok,idle,busy}`）。**过滤关掉时不隐藏**（显示"过滤未开启"），只有尚无片源才隐藏 —— 历史上的"开了才显示"会让用户以为功能不存在。改文案两端同步，另有单测锁定优先级。
  - **遥控器按键约定**：`MENU/INFO` = **唤出/收起上下操作栏**（不再弹"播放控制"弹窗 —— 原弹窗里的倍速/选集/换源/过滤/跳过/退出底栏都有按钮，弹窗已删除）；`BACK` = 面板开着先收面板，否则 2s 内双击退出；面板隐藏时 ←→=快进退、↑↓=上/下一集（需再按一次确认）、OK=播/暂。
  - **底栏按钮即全部播放控制**：上集 / 下集 / 选集 / 倍速 / 换源 / **中转** / **过滤** / 跳过 / 退出。加按钮改 `exo_player_control_view.xml` + `PlayerDialogHelper.bindControlButtons`，新增状态往 `PlayerSession.Host` 加渲染出口（别让 helper 直接摸 View）。
  - **两个开关类按钮（中转 / 过滤）的显示约定**：文案**恒定不变**（就叫「中转」「过滤」，不写"切到X"、不写"过滤 开/关"），文字**不随开关变色**（`jc_ctl_btn_text.xml` 只保留 focused/pressed 分支）；开/关状态一律由**左上角状态点**表达（绿=开 `jc_status_dot_on`、灰=关 `jc_status_dot_off`）。实现上这两个按钮各套一层 `FrameLayout`、点作为兄弟 View 叠在 `top|start` —— 不能用 compound drawable 拼点（`JcPlayerCtlBtn` 的 `drawableTint` 会把整块染成单色、绿点一起被染掉）。**改这两个按钮的文案/配色前先看这条**。
  - **线路（直连 / 中转）**：默认 **关** = 不包代理 —— 清单由设备自己抓 + 端侧混合过滤（见下条"广告过滤"）；开关态持久化在 `PlayerNetworkModeHelper`（prefs `network_relay_enabled`）。开 = 清单包 `/m3u8/proxy` 且 `proxyMedia=1`，分片也经服务器转发，可绕开直连受限的源、代价是更耗带宽（服务端抓不到的源无法中转，`canSwitchNetworkMode` 直接拦下）。**自愈与开关分属两套状态，别合并**：直连失败（CDN 地域封锁/证书链异常）→ 自动把**那一集**标进 `forceRelayIdx`（`PlayerSession` 里的单集自愈，不落盘、不动开关、不改变状态点），中转再失败则标 `forceRawIdx` 回退原始地址（保能播、牺牲过滤）；`isRelay(idx)` = 用户开关 `relayOn` **或** 本集自愈标记，取反仍优先 `forceRawIdx`。顶部曾有常驻 `network_mode_badge`（直连/中转），**已删**（状态统一由底栏按钮的状态点表达）。

## Android APK（单一原生壳）

- **纯原生，不加载 web**：APK 里没有 WebView / Capacitor / Web 壳；启动路径 `EntryRouterActivity`
  （无 UI 转发页）→ `NativeShellActivity`。**前端改动对 APK 不生效**，要改观感必须改原生代码并重新打包。
- **播放器**：`android/player-core` 的 `PlayerActivity`（ExoPlayer/Media3）。原生壳内换源/选集/跳片头片尾/
  自动连播/广告过滤全在端侧完成，与 web 播放页无关。
- **广告过滤 —— 端侧本地过滤是唯一路径**（2026-10-29 起服务端 `/v1/m3u8/filter`、`/v1/m3u8/proxy` 已下线，
  服务器只剩探速 `sample-m3u8`）：设备自己抓 m3u8 → 媒体列表用 `M3u8FilterCore`（Go 内核 Kotlin 移植）
  纯本地绝对化 + 剔广告（`PlayerAdFilterHelper.filterLocallyFirst`，内核异常兜底=返回原始清单不阻塞播放）。
  `FilterPlaylistParser` 对 master 与媒体表都解析，但 **master 层免过滤直通**（`PlayerUrls.hasMediaSegments`
  无 `#EXTINF` 即无分片可剔）。**为什么在端侧**：源站按 IP 拒机房（实测同一 URL 服务端 500/403/连接超时，
  设备侧 200），服务端代理等于每次起播白等一跳，且服务端抓不到的源永远过滤不了。web 端自己有同款本地过滤
  实现（`PlayView.filterPlaylistChain`），两端**不共享代码**。
- 端侧预取 `PlayerPrefetchHelper`：切集要在过滤窗口白等一趟媒体列表过滤（1.4s~5.1s），故进入片尾窗口
  （`progressTick` 里 `remaining <= skipOutroMs + 60s` → `schedule()`）时后台单线程预取下一集，结果放
  `PlayerSession.prefetched`（TTL 10min / 上限 8 条 / `prefetchGen` 代际），并下钻一层预热子表。
  **刻意不做"起播就预取下一集"**（用户 2026-09-25 拍板：10min TTL 覆盖不了 30~45min 的一集）。
  换片/换源/开关切换时 `invalidatePrefetch()`；**切集不走装载路径**，所以缓存能活过切集。
- 本地联调：APK「连按4次返回→改服务器地址」可填 `http://<电脑IP>:3600` 连本地 dev
  （`JEROCINE_DEV_PROXY=<后端站点> pnpm dev --host`）。
- **Web 端播放设置单一数据源 = `web/src/composables/useWebSettings.ts`**：广告过滤(`jc-ad-filter`)、
  自动连播(`jerocine:autoPlayNext`)、弹幕(`jc-danmaku`)、缓冲档位(`jc-buffer-tier`)。读写方是 `/settings`
  配置页与 PlayView；**安卓原生端的设置抽屉是 Kotlin 侧独立一份（prefs `ad_filter_enabled` 等），与 web
  无桥接**，改一端不会同步另一端。
- **普通缓冲的「缓冲中 x%」toast 已下线（2026-10-18 用户要求）**：STATE_BUFFERING 一律只露 spinner
  （loading 态，`buffer_spinner`）；起播/切集过滤窗口显示「正在准备视频 · 广告过滤中」
  （`isFilteringWindow`；**装载即 `markEpisodeSwitching()`** —— setMediaItems 首次装载不触发
  onMediaItemTransition，冷启动起播的过滤窗口此前恒判 false，已修）。百分比只保留在主动「缓存缓冲」
  （`BufferPrefetcher` 自带「缓存缓冲 x%」进度 toast），`PlayerBufferToastPolicy` 已删。
- `jc-assets` 缓存策略 **2026-11-02 起为 NetworkFirst**（3s 网络超时回退缓存；原 CacheFirst 在弱网/离线时
  会把失败响应写进 Cache 抛 `Failed to execute 'put' on 'Cache'`，见 vite.config.ts runtimeCaching 注释）
  —— 不要改回 CacheFirst，也别按旧文档复述。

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
- ⚠️ **布局里禁止写 `?attr/<appcompat 属性>`**（如 `?attr/dialogPreferredPadding`）：弹窗布局由 **Activity 的 inflater** 解析，而原生壳主题 `Theme.JerocineTV` 继承 `android:Theme.Material.NoActionBar`（**非 AppCompat**）→ 解析不到该属性 → `TextView`/`View` 构造直接抛 `UnsupportedOperationException: Failed to resolve attribute at index N`，**点开即崩**（2026-10-12 真机实测：原生壳里「设备诊断」「服务器地址」「检查更新」三个入口全崩；播放器主题恰好是 AppCompat 系所以一直没暴露）。要主题属性就在**代码里** `resolveAttribute(...)` 取值 —— `JcDialog.contentPaddingX(ctx)` 就是这个范式（带 24dp 兜底），界面内边距一律用它，别在 XML 里引 appcompat attr。**改任何共享布局后，务必在原生壳里也点一遍**（壳主题 `Theme.JerocineTV` 不是 AppCompat，播放器主题是）。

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

## Web CSS 通用约束（与端无关）

- **`overflow:hidden` 会把元素变成滚动容器**（即便无滚动条）→ 聚焦其内元素时浏览器 `scrollIntoView`
  会**滚动该容器**，导致整块内容（如详情页 hero 海报+文字，因 `inset:-40px` 模糊背景使可滚区大于可视框）
  整体偏移。要裁溢出又不想被聚焦滚动，用 **`overflow:clip`**。
- 需要横向滚动又要纵向裁切时记住 CSS 规范会把另一轴 `overflow` 强制成 `auto`（造成嵌套滚动容器、
  Router `scrollBehavior{top:0}` 滚错对象），统一用 `overflow-x:clip`。

> 旧的「web TV 模式」字号阶梯（`theme.css` 的 `[data-mode="tv"]` 块）与空间导航（`useSpatialNavigation`）
> 已随 Web 端 TV 模式删除；安卓端的焦点/字号规则在 `android/tvshell` 内自成一套，与本仓 web 样式无关。
