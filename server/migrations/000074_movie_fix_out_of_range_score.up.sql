-- 000074 修正唯一一条越界评分（2026-11-27）
--
-- 实测：SELECT ... WHERE db_score > 10 只命中 1 行（mid=166943, db_score=99.9）。
-- 豆瓣评分合法区间 0–10；99.9 是源站脏数据，参与热度合成与排序会被当成最高分。
-- 写入侧已在 movieRepo.Upsert / BatchUpsert 加 domain.NormalizeDbScore 兜底，
-- 本迁移只清理存量这一条（WHERE 保证幂等、不误伤）。

UPDATE movie SET db_score = 0 WHERE db_score > 10 OR db_score < 0;