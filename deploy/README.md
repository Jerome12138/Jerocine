# Deploy — Docker Compose 部署运维

首次部署的完整步骤见 [`docs/部署指南.md`](../docs/部署指南.md)；本文是日常运维参考。

> 备选方案：[`bare/`](./bare/README.md) —— 不依赖 Docker 的裸机部署（同一套产物包与发布语义，服务器侧 systemctl + 原生 nginx/MySQL/Redis）。

## 目录

```text
deploy/
├─ docker-compose.yml    # mysql / redis / migrate / server / nginx（server 无 build 段, 镜像只由 server-deploy 构建）
├─ deploy.sh             # 一键部署入口（子命令见下表）
├─ Dockerfile.runtime    # 后端运行薄镜像：只 COPY 本机编译好的二进制（distroless nonroot, 监听 3601）
├─ Dockerfile.nginx      # nginx 运行薄配方（随包上送, 包内工具链模式用）
├─ lib/web-release.sh    # 前端发布/回滚纯逻辑（版本目录 / 保留 3 版 / 整版快照）
├─ tests/                # web-release + deploy 自我重启的单测（本机可跑，不需要 docker）
├─ .env.example          # 环境变量模板（cp 为 .env 后填生产值；.env 不入库）
│                        # 每个键的用途/默认值/必填项见 ../docs/环境变量参考.md
├─ data/nginx/nginx.conf # nginx：SPA 静态托管 + /api 反代 + proxy_cache + SW no-cache
│                        # 80 只做 301→https + /healthz；末尾 include conf.d/private/*.conf
│                        # （私有附加站点入口，配置本体在私有仓，不入库）
├─ secrets/              # JWT RS256 密钥对（不入库，须属 65532:65532）
├─ apk/                  # APK 下载目录（须属 65532:65532）
├─ incoming/ · server/   # 上传产物包解包处（不入库）
├─ runtime/              # 随包 tooling/ 自引导落点（不入库；发布的实际施工工具）
└─ data/
   ├─ html/              # 前端产物，挂载给 nginx（不入库，由发布写入）
   ├─ nginx/private/     # 与本站无关的附加站点 server 块（不入库；由私有仓同步）
   ├─ releases/<TS>/     # 每版整版快照（回滚用）
   ├─ debugmap/<TS>/     # 归档 sourcemap（挂载目录之外 ⇒ 公网不可达）
   ├─ packages/          # 上传包留档（可重发/比对，各保留 5 份）
   └─ root-manifest.txt  # 上一版根文件清单（陈旧清理依据）
```

## deploy.sh 子命令

| 子命令 | 作用 |
|---|---|
| `web-deploy <pkg>` | 解包本地上传的前端包 → 发布 → 留档 → reload |
| `server-deploy <pkg>` | 解包后端包（含 migrations/ 与 tooling/）→ 自引导包内工具链到 `runtime/` → 自动迁移（幂等，无新迁移即秒退；失败中止发布）→ 薄运行镜像 → 重建容器 → 等健康 → 清缓存 → 留档 |
| `danmu-deploy <pkg>` | 解包 danmu-service 包（本机 npm 产物 + tooling/）→ 构建 `Dockerfile.danmu`（node:22-alpine 薄镜像）→ `up -d --no-build danmu`（无迁移/无健康检查：不可用期间 Go 网关静默降级"暂无弹幕"） |
| `web-rollback <TS>` | 整版回滚（`index.html` + `sw.js` + `workbox-*.js` 三件套），TS 见 `data/releases/` |
| `web-init` | 【一次性】把旧容器镜像内产物搬到挂载目录（切挂载迁移用） |
| `nginx` | 只重建 nginx 容器（树上手工改 nginx.conf 后的运维工具），**不产出前端文件** |

> `git pull` 后脚本会用新版本重新 exec 自己一次（防脚本执行中被覆写），日志看到两轮 pull 属预期 —— 仅 **legacy 路径**（旧格式包）会这样。
> **发布边界（2026-10-22 起，树上现编译已删除）**：产物包自带 `tooling/`（部署脚本 + lib + compose + Dockerfile + nginx.conf，与二进制同包同版）—— 服务器端自引导到固定目录 `deploy/runtime/` 并以包内版本执行，**不 `git pull`、不要求树最新、无 push 前置**；只有旧格式包（无 `tooling/`，回滚场景）走 `git pull --ff-only` + 树内执行。更早的包（无 `migrations/`，自动迁移上线前打的）会响亮跳过迁移，用于回滚旧版。应急自行构建（不建议）：见 `docs/部署指南.md`「应急」。

> **⚠️ 手动 compose 的 env 真相（2026-10-31 事故）**：容器实际使用的 compose 是 `deploy/runtime/docker-compose.yml`
> （随最近一次 server-deploy 落地，配套 `runtime/deploy.env` 上下文）。在树内 `~/jerocine/deploy` 手跑
> `docker compose up -d` 会以**树内版本**重建容器 —— 树内 env 落后于 runtime 时（如缺 `DANMU_API_TOKEN`）
> 会**静默丢功能**（弹幕全空 12h 实录，`Enabled()=false` 降级不报错）。手动操作请镜像 deploy.sh 的参数：
> `cd ~/jerocine/deploy && sudo docker compose --env-file .env --env-file runtime/deploy.env -f runtime/docker-compose.yml up -d <svc>`

## 日常更新

> ⚠ **一次性迁移（旧「命名卷 jerocine_uploads」部署适用）**：000042 起文件仓改宿主机目录
> `/data/filestore`（`FILESTORE_HOST_DIR`），DB 只存裸 key —— 升级前先把旧卷内容拷进新目录，
> 否则 `up -d` 后全站图片 404：
>
> ```bash
> docker run --rm -v jerocine_uploads:/from -v /data/filestore:/to alpine \
>   sh -c 'cp -a /from/. /to/ && chown -R 65532:65532 /to'
> ```
>
> 首次部署（无旧卷）不需要这一步。详见 `.env.example` 的 `FILESTORE_HOST_DIR` 注释。

常规做法 = **本机构建 → 压缩包上传 → 服务器只解包**（服务器不需要 Node/pnpm/Go，也不攒 docker 构建缓存）：

```bash
# 前端：本机构建（注入 JC_BUILD_TS + 布局断言）→ tar.gz → SSH 上送 → 远端 web-deploy
bash scripts/build-web.sh          # 只构建打包
bash scripts/deploy-web.sh         # 构建 + 上传 + 发布（一步到位）
bash scripts/deploy-web.sh --pkg <tgz>   # 复用已构建的包

# 后端：本机 CGO_ENABLED=0 交叉编译 linux/amd64 → tar.gz → 上送 → 远端 server-deploy
bash scripts/build-server.sh       # 只编译打包
bash scripts/deploy-server.sh      # 编译 + 上传 + 发布（一步到位）
```

需要 SSH 别名（`~/.ssh/config` 配 `Host jerocine`）。覆盖默认值：`JEROCINE_SSH_HOST` / `JEROCINE_DEPLOY_DIR`（默认 `/home/ubuntu/jerocine/deploy`）/ `JEROCINE_DOWNLOAD_DIR`（本机产物落地目录）。

### 上送通道（`scripts/lib/upload-over-ssh.sh`）

三份 `deploy-*.sh` 的上传段共用这一个实现，**内置两条通道**（`direct` 整包一条流 / `chunk` 单流
追加式断点续传），**不设 `JEROCINE_UPLOAD_MODE` 时自动选路**：

| 条件 | 通道 | 理由 |
| --- | --- | --- |
| 有外部通道通过扩展点接管（见下） | 外部通道 | 由它自己决定（例如按包体大小走中转） |
| 没有外部通道，且在 agent 命令沙箱里 | `chunk` + 1MB 分段 | 沙箱单条命令流闸 ~1–2MB，直传必死且活不到"回退"那步 |
| 其余情况 | `direct` | 一条连接跑完，最省事 |

自动选中的外部通道失败会自动**回退** `direct|chunk` 重跑一次并打印警告（显式指定通道时不回退：
要的就是那条路的成败）。强制某条通道：

```bash
JEROCINE_UPLOAD_MODE=direct bash scripts/deploy-web.sh   # 强制整包直传
JEROCINE_UPLOAD_MODE=chunk  bash scripts/deploy-web.sh   # 强制断点续传
```

**外部通道扩展点**（2026-11-20）：本库刻意不内置任何具体中转。需要时在自己的仓里写一个 `.sh`，
用 `JEROCINE_UPLOAD_EXTRA=<文件>[,<文件>]` 注册进来（库加载时 source，**不用改本文件**）：

```bash
# my-channel.sh
upload_auto_prefer() {                # $1 = 包体字节数; 回显通道名 = 优先用它
  [ "$1" -ge 524288 ] && printf 'mychannel\n'
  return 0
}
upload_channel_mychannel() {          # <ssh> <host> <本地文件> <远端路径> <sha256> <字节数>
  ...
}
```

- `upload_auto_prefer` 回显的通道名必须已注册，否则忽略并走内置默认；
- 通道函数返回 0 = 成功（**远端内容必须与传入的 sha256 一致**，调用方据此判定）；
- `JEROCINE_UPLOAD_EXTRA` 指向的文件不存在只告警，不影响内置通道。

**chunk（断点续传）** 的行为：

- 远端先写 `<包名>.<sha12>.jcpart`，每次连接前问远端"已收多少字节"，只补发剩余部分；
- 断线 / 彻底停滞（默认 45s 零进度）自动重连接着传，**不会从头重来**；**慢但一直在动不掐**（掐掉会丢掉在途缓冲，实测一次丢 1.6MB）；
- 传满后先在远端校验 sha256，一致才 `mv` 落位（坏包绝不落到正式路径）；
- 秒传（所有通道通用）：远端已有同内容文件（sha256 一致）直接跳过。

为什么不用续传当默认：多一次连接就是纯开销 —— 国内/同城链路上直传一次跑完，不该让所有使用者
替少数慢链路付握手成本。**路由交给自动选路，不再固定 `chunk`**
（源站在新加坡：8MB 直传 50s 但十几分钟就被 reset 一次、断了从 0 重来；旧的 1MB 切片续传要
**438s**，因为每片两次 ssh 往返）。大包可经 `JEROCINE_UPLOAD_EXTRA` 注册的外部通道中转；
该通道的具体实现在使用方自有环境里，公开仓只提供注册与回退机制。

## 前端发布语义

- 静态目录是**宿主机挂载** `data/html`（不在镜像内），这是"保留 3 版 / 整版回滚"的前提
- 版本目录 `assets/<TS>/` 只保留最近 **3** 版；`*.map` 归档到 `data/debugmap/`（不上线）
- `assets/<TS>/` 含 **legacy 兼容产物**（plugin-legacy 给低版本 WebView 的双产物），体积大属预期；sw.js precache 已排除，发布链无需特殊处理
- 每次发布按 `data/root-manifest.txt` 清理"上一版有、本版没有"的根文件（运维手工放进挂载目录的东西不会被误删）
- 顺序约束：**先写目录、最后 reload**（无 404 窗口）
- 空挂载守卫：`web-deploy` / `nginx` 在挂载目录 `data/html` 为空时拒绝执行（防空站点 404）
- 纯逻辑单测：`bash tests/web-release.test.sh`（83 断言）· `bash tests/deploy-reexec.test.sh`（4 断言）· `bash tests/server-migrate.test.sh`（32 断言）· `bash tests/bare-deploy.test.sh`（74 断言）· `bash tests/tooling-selfcontain.test.sh`（84 断言，自包含端到端）· `bash tests/upload-over-ssh.test.sh`（55 断言，假 ssh + 桩通道覆盖自动选路/扩展点/回退/直传/续传/分段/秒传/坏进度）

## 缓存清理（手动）

`deploy.sh` 与 `server-deploy` 已内置；排障手动清：

```bash
# ① nginx proxy_cache（/api 缓存 7 天）
sudo docker exec jerocine_nginx sh -c "rm -rf /var/cache/nginx/api/* && nginx -s reload"
# ② Redis 应用层缓存（DB0；DB1 禁动）
RP=$(grep -E '^REDIS_PASSWORD=' .env | cut -d= -f2-)
sudo docker exec -e REDISCLI_AUTH="$RP" jerocine_redis redis-cli --no-auth-warning -n 0 FLUSHDB
```

## 健康检查

```bash
sudo docker compose ps                 # 全部应为 healthy（server 内置 -healthcheck 子命令）
curl -sk https://localhost/            # 前端 200
curl -sk https://localhost/api/v1/films?page=1   # API 200
sudo docker logs jerocine_server       # 日志
```

## APP 版本管理

APK 版本检查/灰度在管理后台 `/manage` 的「APP 版本管理」维护（存 DB），APK 文件放入 `deploy/apk/` 供下载。
