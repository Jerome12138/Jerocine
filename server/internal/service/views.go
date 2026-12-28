package service

import (
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// 服务层读模型(可缓存/可被 handler 直接映射为 DTO)。

// HomeRow 首页一个分类区块。
type HomeRow struct {
	Nav    entity.Category      `json:"nav"`
	Latest []entity.MovieSearch `json:"latest"`
	Hot    []entity.MovieSearch `json:"hot"`
}

// HomeData 首页聚合(后端完成 merge/排序, 前端不再补偿)。
type HomeData struct {
	Categories []*entity.CategoryNode `json:"categories"`
	// Hot 全站**跨类别**热榜(首页「🔥 热门榜单」行, 不按 pid)。这是全站唯一的跨类别榜单 ——
	// Rows[].Hot 是"该分类的热榜", 两者口径不同, 不可互相替代(见方案 §8.1①)。
	Hot  []entity.MovieSearch `json:"hot"`
	Rows []HomeRow            `json:"rows"`
}

// ClassifyData 分类页各榜。
// 「最近更新」分区已于 2026-11-07 整体下线(用户拍板: update_stamp 是收录时间, 不具参考价值) ——
// 字段从响应里撤掉; TV 旧 APK 的 Kotlin 模型对该键有 emptyList 默认值, 且段渲染自带空段过滤, 优雅降级。
type ClassifyData struct {
	News []entity.MovieSearch `json:"news"`
	Top  []entity.MovieSearch `json:"top"`
	// Score 高分榜(db_score > 0 且排除解说)。ScoredCount 为该分类有评分的影片总数:
	// 为 0 时 Score 必为空, 前端据 ScoredCount 决定要不要渲染这个分区。
	Score       []entity.MovieSearch `json:"score"`
	ScoredCount int64                `json:"scoredCount"`
}

// PlaySourceView 一个播放源(对齐 OpenAPI PlaySource: id/name/episodes)。
type PlaySourceView struct {
	Id       string           `json:"id"`
	Name     string           `json:"name"`
	Episodes []entity.Episode `json:"episodes"`
	// Epids 与 Episodes **等长**的集身份（P1-1b, 2026-11-10）：来自派生表 movie_episode_epid；
	// 空串 = 该集未派生/不产身份 ⇒ 端侧回退实时解析。
	//
	// ⚠️ **2026-11-11 修复（生产实测）**：这里原来是 `json:"-"`，但本结构整体进 Redis 详情缓存
	// （`cache.KeyMovieDetail`）⇒ `json:"-"` 让 Epids **存不进缓存、缓存命中时读回来即丢**
	// ⇒ 出参 `sources[].episodes[].epid` **永远为空**（库侧有数据也带不出来，实测已复现）✗。
	// 改为普通字段（`omitempty`：未派生时不占体积）。出参侧仍由 `dto.toSources` 映射到
	// `episodes[].epid`，本字段只用于**穿过缓存**。
	Epids []string `json:"epids,omitempty"`
}

// FilmDetailData 影片详情(详情主体 + 多源播放)。
type FilmDetailData struct {
	Movie   entity.Movie     `json:"movie"`
	Sources []PlaySourceView `json:"sources"`
}

// CardPage 卡片分页。
type CardPage struct {
	List  []entity.MovieSearch `json:"list"`
	Total int64                `json:"total"`
	Page  repository.Page      `json:"page"`
}

// BoardOption 热榜筛选的榜单维度(value=集合名, label=中文名)。
type BoardOption struct {
	Value string `json:"value"`
	Label string `json:"label"`
}

// HotBoardFiltersData 热榜筛选维度: 榜单固定来自豆瓣 8 榜, 年份/地区/语言/分类由在榜影片聚合。
type HotBoardFiltersData struct {
	Boards    []BoardOption `json:"boards"`
	Years     []int         `json:"years"`
	Areas     []string      `json:"areas"`
	Languages []string      `json:"languages"`
	// Pids 在榜影片(pid/cid 并集)真实命中的分类 id; 前端据此只列「有数据」的分类。
	Pids []int64 `json:"pids"`
}

// BoardCandidate 轮播候选一位: 影片读模型 + 快照榜位/位次 + 候选分 + 大陆保底标记。
type BoardCandidate struct {
	entity.MovieSearch
	Board      string `json:"board"`
	Rank       int    `json:"rank"`
	Score      int    `json:"score"`
	Guaranteed bool   `json:"guaranteed"`
}
