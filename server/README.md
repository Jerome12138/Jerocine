# Jerocine Server

Jerocine 后端。

- 提供各端（Web SPA / 安卓 TV 原生客户端）所需的 `/api/v1` REST API，以及采集（spider）、直播、弹幕聚合网关、统一任务中心与管理端接口
- Go（见 `go.mod`）+ gin + gorm + go-redis，golang-migrate 管理版本化 DDL
- 设计原则：MySQL 唯一权威真相；Redis 纯缓存（可回源）；读路径物化 + cache-aside；语义化 HTTP 契约
- 契约唯一依据：`openapi/openapi.yaml`（OpenAPI 3.1，`/api/v1` 前缀）

## 目录结构

```text
server/
├─ cmd/server/        入口（组合根）: Config(fail-fast) → MySQL/Redis → blob → repository
│                     → service/engine → handler → /api/v1 → cron → 监听;
│                     含 -healthcheck 子命令（distroless 镜像无 curl，compose 探针用）
├─ internal/          全部业务代码（禁止被外部项目 import）
│  ├─ config/         单一配置加载，env 驱动，fail-fast
│  ├─ domain/         领域层: entity + repository 端口（纯领域，不 import db/redis）
│  ├─ dto/            请求/响应结构与错误格式（RFC7807 风格）
│  ├─ handler/        HTTP 处理器（参数绑定 → 调 service）
│  ├─ service/        业务逻辑（影片/用户/采集/豆瓣/横图/直播/弹幕/任务中心…）
│  ├─ repository/     mysql 仓储实现（含 FULLTEXT 检索、影子表 reindex、事务）
│  ├─ cache/          cache-aside 封装: keys / invalidate / lock / ratelimit / jobprogress
│  ├─ middleware/     auth(JWT) / 限流 / CORS 等
│  ├─ platform/       基础设施: db / redis / auth / blobstore / mailer / safehttp / reqctx
│  ├─ router/         /api/v1 路由注册（200+ 个端点）
│  ├─ spider/         采集引擎: fetch / parse / engine（XML+JSON 采集源、分页抓取、入库）
│  ├─ danmu/          弹幕聚合客户端（danmu_api 侧车，dandanplay v2 兼容）
│  ├─ live/           直播源拉取（m3u / XMLTV EPG）与咪咕签名
│  ├─ tmdb/           TMDB 客户端（横图检索 / 候选 / 详情）
│  ├─ douban/         豆瓣匹配与评分
│  ├─ macrep/         域名替换（规则解析 / 预览 / 执行）
│  ├─ taskcenter/     统一任务中心（注册表 / 台账 / 调度语义）
│  └─ errclass/       错误分类与重试判据
├─ migrations/        golang-migrate 版本化 SQL（勿手工改库）
├─ openapi/           API 契约（openapi.yaml）
├─ go.mod / go.sum
└─ README.md
```

依赖流向：`handler → service → repository(+cache decorator) → db`，领域层不依赖具体基础设施。

## 本地开发

```bash
cd server
go build ./...            # 编译
go test ./...             # 单测
go vet ./...              # 静态检查
go run ./cmd/server       # 本地运行（需配置 env，逐项见 docs/环境变量参考.md）
```

## 部署

常规发布 = **本机构建 → SSH 上送 → 服务器解包**：`bash scripts/deploy-server.sh`（详见根
[`docs/部署指南.md`](../docs/部署指南.md) 与 [`deploy/README.md`](../deploy/README.md)）。

容器：`deploy/Dockerfile.runtime`（薄运行镜像：COPY 本机交叉编译的二进制，distroless nonroot，监听 3601）；
`deploy/Dockerfile.nginx`（nginx 运行镜像）；`deploy/Dockerfile.danmu`（弹幕聚合侧车 danmu_api 镜像）。
compose 服务：mysql / redis / migrate / server / nginx / danmu。
