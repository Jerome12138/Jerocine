-- 000087 清理旧口径测速样本（2026-12-28 测速口径改版）
--
-- 2026-12-28 起播放侧测速（web 测播放 / 安卓源测速）改为「中间分片整片下完耗时，按片长
-- 归一到每 5 秒内容多少 ms」；旧样本（kind=play/app）量的是旧口径（web 首片 TTFB、安卓
-- 媒体清单 GET），与新样本量级差 4~5 倍，混在同一张表里算 P90 会污染档位（优选/较差）。
-- 故一次性删除旧口径的播放侧样本；采集侧样本（kind=api，采集接口延迟）未改口径，保留。
--
-- 顺带清掉 source_health.play_latency_web（上一次浏览器测播放的结果，旧口径值）→ 归零
-- 表示「未测」，等下一次「测播放」重新写入新口径值。
DELETE FROM source_speed_sample WHERE kind IN ('play', 'app');

UPDATE source_health
   SET play_latency_web = 0, play_checked_at = 0
 WHERE play_latency_web <> 0 OR play_checked_at <> 0;
