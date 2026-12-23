-- 000083 影片 TMDB 身份：横图回填(TMDB 检索)命中时一并记下 TMDB id 与类型；后台影片详情展示（带链接）。
ALTER TABLE movie
    ADD COLUMN tmdb_id BIGINT NOT NULL DEFAULT 0 COMMENT 'TMDB 条目 id（横图回填时记录；0=未匹配）',
    ADD COLUMN tmdb_kind VARCHAR(8) NOT NULL DEFAULT '' COMMENT 'TMDB 条目类型: movie / tv';
