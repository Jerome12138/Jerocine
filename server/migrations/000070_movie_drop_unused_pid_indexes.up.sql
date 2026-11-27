-- 000070 删除 movie 上从未被使用的三个 pid 系索引（2026-11-27）
--
-- 依据（线上 performance_schema.table_io_waits_summary_by_index_usage，实例运行 4.5 天）：
--   idx_pid_update   COUNT_STAR=0
--   idx_pid_hits     COUNT_STAR=0
--   idx_pid_release  COUNT_STAR=0
-- 代码侧同样无任何语句对 movie 按 update_stamp/hits/release_stamp 过滤或排序
-- （按 pid 排序的是影子表 movie_search，它自己有同名的三个索引）。
-- 占用约 24MB，且每次 upsert 都要维护三棵多余索引树。

ALTER TABLE movie
  DROP KEY idx_pid_update,
  DROP KEY idx_pid_hits,
  DROP KEY idx_pid_release;