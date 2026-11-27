-- 000076 用"生成列 + 组合索引"从根上解决欠账扫描（2026-11-27 用户要求：不要强加索引提示）
--
-- 根因：查询条件 db_score=0 命中 10 万行（占全表 60%），任何以 db_score 打头的索引都谈不上选择性，
--       优化器自然回退主键顺序扫（rows≈9.4 万）。真正"待补查"的集合是 **有豆瓣 id 却没有评分**
--       —— 这是两个列的组合语义，不是单列值，所以之前无论建 (db_score, mid) 都无效。
--
-- 解法：把"待补查"沉淀成一个 STORED 生成列 need_score（由 db_id/db_score 自动维护，应用无需写入），
--       再按 (need_score, mid) 建索引。该列全表只有约 2.7 万行为 1，且天然按 mid 有序，
--       优化器无需任何提示就会选它。
--
-- 同时删除 000068 建的 idx_douban_scan：它被新索引完全取代，留着只会增加写放大。

ALTER TABLE movie
  ADD COLUMN need_score TINYINT
    GENERATED ALWAYS AS (IF(db_id > 0 AND db_score = 0, 1, 0)) STORED
    COMMENT '1=有豆瓣 id 但无评分（生成列，自动维护）',
  ADD KEY idx_need_score (need_score, mid),
  DROP KEY idx_douban_scan;
