-- 000073 删除 movie.idx_deleted_at（2026-11-27）
--
-- 依据：
--   1. 数据：deleted_at<>0 只有 3 行（165,852 中的 0.0018%），索引毫无选择性；
--   2. 使用：4.5 天内被读 3,639,407,231 次 —— 几乎每次都是"用一棵全命中的索引扫半张表"；
--   3. 覆盖：本次 000068(db_score,mid) / 000069(pub_date) / 000071(db_id,deleted_at) /
--      000072(hot_rank) 落地后，movie 上所有按 deleted_at=0 过滤的语句都有更优索引可选；
--      剩下没有索引可用的（actor LIKE '%x%'）本来就是全表扫，去掉本索引只是少一层回表。
--
-- 风险与观察：这是一笔"改变执行计划"的删除，发版后需观察慢查询与 EXPLAIN 是否退化为 ALL。
-- down 可完整恢复。

ALTER TABLE movie
  DROP KEY idx_deleted_at;