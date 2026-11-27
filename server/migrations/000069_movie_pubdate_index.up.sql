-- 000069 §4 豆瓣近半年同步的 pub_date 索引（2026-11-27）
--
-- 查询（movie_repo.ListDoubanScoreTargets + PubMonthFrom）：
--   WHERE deleted_at=0 AND db_id>0 AND pub_date>=? ORDER BY pub_date DESC, mid DESC LIMIT 4000
-- 现状：走 idx_deleted_at（deleted_at<>0 只有 3 行，毫无选择性）再 Using filesort。
-- pub_date 实测只有 4 种形态（'' / YYYY / YYYY-MM / YYYY-MM-DD），
-- LEFT(pub_date,7) >= X 与 pub_date >= X 实测 0 行不等价差异，后者可走索引顺序。

ALTER TABLE movie
  ADD KEY idx_movie_pubdate (pub_date);