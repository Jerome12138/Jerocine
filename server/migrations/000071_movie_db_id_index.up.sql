-- 000071 §1 db_id 索引（2026-11-27）
--
-- 线上 evidence：idx_deleted_at 4.5 天被读 36 亿次，而 deleted_at<>0 只有 3 行（选择性 0.0018%），
-- 所有 db_id 查询都被它"假过滤"成 7.7 万行扫描：
--   HotCandidatesByDbIds  : WHERE db_id IN (...) AND deleted_at=0
--   DbIdsByMids           : WHERE mid IN (...) AND db_id > 0   （mid 走 PK，db_id 条件另说）
--   douban 取片单         : WHERE db_id > 0 ...
-- (db_id, deleted_at)：db_id 等值/IN 打头，deleted_at 收尾，一次索引范围取到目标行。

ALTER TABLE movie
  ADD KEY idx_movie_db_id (db_id, deleted_at);