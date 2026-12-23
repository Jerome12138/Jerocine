-- 回滚 000083: 移除影片 TMDB 身份两列。
ALTER TABLE movie
    DROP COLUMN tmdb_id,
    DROP COLUMN tmdb_kind;
