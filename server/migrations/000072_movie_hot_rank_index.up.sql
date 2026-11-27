-- 000072 hot_rank 索引（2026-11-27）
--
-- ListHotBoard: WHERE hot_rank > 0 —— 实测只有 435 行命中，但现在是 type=ALL 全表扫 154,353 行。
-- 单列索引即可把每次榜单刷新从全表扫降到几百行的范围扫。

ALTER TABLE movie
  ADD KEY idx_movie_hot_rank (hot_rank);