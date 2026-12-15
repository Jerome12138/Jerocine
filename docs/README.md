# docs 索引

公开仓只放**代码**与**可公开的通用文档**。本目录是后者，结构如下。

```
docs/
├── README.md               ← 本文件（索引）
├── 部署指南.md              部署/发布/回滚/应急构建
├── 架构蓝图.md              系统分层与模块边界
├── 环境变量参考.md          后端环境变量全集与默认值
├── TMDB-API-Key申请与配置.md
├── m3u8-filter-ALGORITHM.md  直播 m3u8 广告过滤算法
├── design/                设计令牌、组件规格、页面稿、UX 设计；
│                          另含两份**已落地功能**的设计说明（任务管理、账号注册）
└── specs/                 当前仍在遵守的「活约定」（见下）
```

跨端共享的测试夹具在仓库根 `fixtures/`（例：`fixtures/m3u8-filter/cases.json`，三端算法一致性由它裁决），
见 `fixtures/README.md`。

## specs/ 的边界（重要）

只放**当前仍在遵守的活约定**：

| 文件 | 内容 | 谁在引用 |
|---|---|---|
| `manage-ui-spec.md` | 管理端组件 API / 行为 / 验收标准 + 「强制约定（先读）」 | `CLAUDE.md`、`usePagedList.ts`、`constants.ts` |
| `manage-controls-spec.md` | 控件度量（尺寸档/底色分层/滚动条/标题形态）+ §9 速查 | `CLAUDE.md`、`web/docs/css-architecture.md` |

**不放在这里**：一次性批次执行期的 plan / spec（迁移 A~D、组件化二期、buffer-perf、player-fix……
它们写的是「当时那条分支上怎么执行」）。这类文档归档在维护者私有仓，不进公开仓
——clone 下来的人不需要它们，也没人再按它们施工。

判断标准只有一条：**这份文档现在还有人要遵守吗？**
- 是 → 可以放（且必须写成现状口吻：能力 / 约定 / 落点，而不是"计划 + 未动工 + 评审记录"）；
- 否（只是当时怎么做的记录）→ 归档到私仓。

## 其他文档在哪

- **个人笔记、批次过程文档、审查报告、运维档案、事故复盘** → 私有仓 Harness（不在本仓）
- **Web 侧样式架构**：`web/docs/css-architecture.md`（CSS 两段式层叠与硬约定，代码级）
- **工程约定与命令**：根目录 `CLAUDE.md`
