ALTER TABLE movie
  ADD COLUMN need_score TINYINT GENERATED ALWAYS AS (IF(db_id > 0 AND db_score = 0, 1, 0)) STORED,
  ADD KEY idx_need_score (need_score, mid);
