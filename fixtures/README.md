# fixtures/ —— 跨端共享的测试夹具

本目录放**三端（Go / TypeScript / Kotlin）必须逐字节对齐**的语料，
不是业务数据、也不是运行时资源。

## `m3u8-filter/cases.json`

直播 HLS 广告过滤的**黄金夹具**（20 条用例）：每条给出 `base` / `m3u8` / `filterAds` 输入
与 `expected.text` / `expected.filtered` / `expected.total` 输出。

- 算法规范：`docs/m3u8-filter-ALGORITHM.md`
- 消费方（改规则必须一起重跑）：
  - web：`web/src/utils/m3u8Filter.spec.ts`（按仓库相对路径直接读本文件）
  - Android：`android/player-core/src/test/java/com/jerocine/player/M3u8FilterCoreTest.kt`
    （先找 classpath resource，找不到再回溯到本目录）
- 夹具里的域名与分片名都是示例值（`cdn.example.com` / `ads.evil...`），不含任何真实源地址。

## 维护约定

1. **夹具是唯一裁决**：三端实现对不一致时以本文件为准，而不是"以某端行为为准"。
2. 改算法 → 先补用例 → 三端实现同步 → 三端测试全绿，才可提交。
3. 用例只增不改：需要改变既有语义时，新增一条并标注旧用例为何作废，保留历史以免"悄悄改行为"。
