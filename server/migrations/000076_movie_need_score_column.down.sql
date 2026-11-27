ALTER TABLE movie
  ADD KEY idx_douban_scan (db_score, mid),
  DROP KEY idx_need_score,
  DROP COLUMN need_score;
