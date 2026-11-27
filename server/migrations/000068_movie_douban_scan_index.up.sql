-- 000068 豆瓣欠账补查的扫描索引（2026-11-27）
--
-- 补查按 mid 递增扫描：WHERE deleted_at=0 AND db_id>0 AND db_score=0 AND mid>? ORDER BY mid ASC LIMIT 2000
-- 现状 EXPLAIN：type=range key=PRIMARY rows≈77164 filtered=1.11%（沿主键扫 7.7 万行才凑够 2000），
--   因为 db_score=0 稀疏（27k/165k），而没有任何索引能同时覆盖"过滤 + mid 有序"。
-- 加 (db_score, mid)：db_score=0 走范围、mid 天然有序 ⇒ 扫描量与候选量同量级，排序免费。

ALTER TABLE movie
  ADD KEY idx_douban_scan (db_score, mid);
