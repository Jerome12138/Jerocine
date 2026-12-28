-- 000088 movie_search.hot_rank 索引（2026-12-29）。
-- 热榜底集 `hot_rank > 0` 只 300 余行，但没有 hot_rank 索引 → 每条热榜查询（/hotboard 的
-- count/find、/hotboard/filters 的 5 个维度聚合）都退回 idx_deleted_at 扫 8.7 万行（实测 ~220ms/次）。
-- 2026-12-29 热榜分类筛选改成 (pid=? OR cid=?) 后 OR 让优化器放弃 idx_pid_*，分类筛选从 ~2ms
-- 掉到 ~540ms，故补上该索引把底集查询压回索引范围扫（~340 行）。
CREATE INDEX idx_hot_rank ON movie_search (hot_rank);
