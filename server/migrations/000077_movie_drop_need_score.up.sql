-- 000077 回退 need_score（2026-11-27 实测结论：必要性不成立，代价却落在采集写入上）
--
-- 实测（线上 16.5 万行）：
--   走 need_score=1 + idx_need_score(need_score,mid)：28.4ms
--   直接 db_score=0 + db_id>0（主键顺序扫）：17.5ms
-- 即新索引不仅没被选中，反而更慢；而它是**采集 upsert 每次都要维护**的额外索引。
-- 欠账补查是日频任务、每批 2000 条，18ms 的成本完全可以接受，不需要为它付出写放大。

ALTER TABLE movie
  DROP KEY idx_need_score,
  DROP COLUMN need_score;
