package dto

import (
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/douban"
	"server/internal/service"
	"server/internal/tmdb"
)

// normBackdrop 对外输出前归一化: 检索无果哨兵不外泄, 统一为空串。
func normBackdrop(b string) string {
	if b == tmdb.MissMark {
		return ""
	}
	return b
}

// Card 影片卡片(裁剪字段, 跨国线路减重)。
type Card struct {
	Mid   int64  `json:"mid"`
	Name  string `json:"name"`
	Cover string `json:"cover"`
	// Poster 横图(16:9)。数据列是 movie_search.backdrop; JSON 字段名沿用前端 TS 契约的
	// poster(前端早已按"有则用、无则回退 cover"预留了该字段), 首页兜底轮播零改动点亮。
	Poster   string  `json:"poster,omitempty"`
	Cid      int64   `json:"cid"`
	Pid      int64   `json:"pid"`
	CName    string  `json:"cName"`
	SubTitle string  `json:"subTitle"`
	Area     string  `json:"area"`
	Year     int     `json:"year"`
	State    string  `json:"state"`
	Remarks  string  `json:"remarks"`
	DbScore  float64 `json:"dbScore"`
	// PubDate 上映日期(ISO 前缀串: 2026-09-11 / 2026-07 / 2007), 空 = 源站未提供。
	// 源站覆盖率低且随机, 故 omitempty —— 没值就不占 payload。
	PubDate string `json:"pubDate,omitempty"`
	// HotRank 当前豆瓣榜位(1 起), 0 = 不在榜。前端据此显示 "Hot No.N" 角标;
	// omitempty 让 15 万部榜外影片的卡片不带这个字段。
	HotRank int `json:"hotRank,omitempty"`
	// HotBoard 榜位来源榜单中文名(如 "热门电影"), 与详情页同口径 ——
	// 同一部片在多个集合各有位次, 光看 "Hot No.N" 分不清是哪个榜。不在榜时缺省。
	HotBoard string `json:"hotBoard,omitempty"`
	// ClassTag 类型标签(如 "动作,冒险"), 前端按逗号/顿号/斜杠拆分展示。
	// 首页无轮播位时兜底取的就是卡片(见 HomeView.heroItems), 带上它兜底路径才有标签行;
	// omitempty 让无标签影片的卡片不占 payload。
	ClassTag string `json:"classTag,omitempty"`
}

func ToCard(m entity.MovieSearch) Card {
	return Card{
		Mid: m.Mid, Name: m.Name, Cover: m.Cover, Poster: normBackdrop(m.Backdrop), Cid: m.Cid,
		Pid: m.Pid, CName: m.CName,
		SubTitle: m.SubTitle, Area: m.Area, Year: m.Year, State: m.State, Remarks: m.Remarks, DbScore: m.DbScore,
		PubDate: m.PubDate, HotRank: m.HotRank,
		// 榜单名走公共兜底: 缺 hot_board 时按分类热榜补全(不要只显示"热门")。
		HotBoard: douban.HotBoardLabel(m.Pid, m.HotBoard, m.HotRank), ClassTag: m.ClassTag,
	}
}

func ToCards(list []entity.MovieSearch) []Card {
	out := make([]Card, 0, len(list))
	for _, m := range list {
		out = append(out, ToCard(m))
	}
	return out
}

// ManageFilmRow 后台影片列表行: 公开 Card + 软删标记。
// 单独定义而不给 Card 加字段, 是为了不把 deletedAt 泄漏到公开接口契约里。
type ManageFilmRow struct {
	Card
	DeletedAt int64 `json:"deletedAt"`
	// SourceCount 该片详情页实际可切线路数: 主源行(mid 命中) ∪ 补充源行(match_key 关联),
	// 按 site_id+play_from 去重, 与 FilmDetail/公开 assembleSources 同口径。
	// 源数统计失败时为 0 —— 前端把 0 与缺省同样按"—"显示, 不因统计失败拖垮列表。
	SourceCount int `json:"sourceCount"`
}

func ToManageFilmRow(m entity.MovieSearch, sourceCount int) ManageFilmRow {
	return ManageFilmRow{Card: ToCard(m), DeletedAt: m.DeletedAt, SourceCount: sourceCount}
}

// ToManageFilmRows 后台影片列表批量转换; counts 为各 mid 的详情口径线路数(缺省 0)。
func ToManageFilmRows(list []entity.MovieSearch, counts map[int64]int) []ManageFilmRow {
	out := make([]ManageFilmRow, 0, len(list))
	for _, m := range list {
		out = append(out, ToManageFilmRow(m, counts[m.Mid]))
	}
	return out
}

// Episode 单集。
type Episode struct {
	Episode string `json:"episode"`
	Link    string `json:"link"`
	// Epid 集身份（P1-1b, 2026-11-10）：派生表 `movie_episode_epid` 下发的 5 段串；
	// **空/缺省 = 未派生或不产身份** ⇒ 端侧回退实时解析（过渡期口径见方案 §4.6）。
	Epid string `json:"epid,omitempty"`
}

// PlaySource 一个播放源(契约: id/name/episodes)。
type PlaySource struct {
	Id       string    `json:"id"`
	Name     string    `json:"name"`
	Episodes []Episode `json:"episodes"`
	// Tier 采集源质量档位(2026-12-25, 只读标记): preferred 优选 / normal 普通 / poor 较差;
	// 空/缺省 = 未评（无足够样本）。客户端用它做「优选源永远排前 + 自动切源只在优选源」。
	Tier string `json:"tier,omitempty"`
	// Resolution 主分辨率(2026-12-25): 近 30 天 app 测速样本里出现最多的分辨率(如 1920x1080);
	// 空/缺省 = 无样本/未解析到（源列表展示用）。
	Resolution string `json:"resolution,omitempty"`
	// Label 采集源标签(2026-12-29): 后台采集源页维护的线路说明（如「高清」「播放快/高清」）;
	// 空/缺省 = 未填。端侧要展示时直接用（服务端先下发）。
	Label string `json:"label,omitempty"`
}

func toEpisodes(eps []entity.Episode, epids []string) []Episode {
	out := make([]Episode, 0, len(eps))
	for i, e := range eps {
		epid := ""
		if i < len(epids) {
			epid = epids[i]
		}
		out = append(out, Episode{Episode: e.Episode, Link: e.Link, Epid: epid})
	}
	return out
}

func toSources(srcs []service.PlaySourceView) []PlaySource {
	out := make([]PlaySource, 0, len(srcs))
	for _, s := range srcs {
		out = append(out, PlaySource{Id: s.Id, Name: s.Name, Episodes: toEpisodes(s.Episodes, s.Epids)})
	}
	return out
}

// FilmDetail 影片详情(契约: 含 sources)。
type FilmDetail struct {
	Mid      int64   `json:"mid"`
	Name     string  `json:"name"`
	Cover    string  `json:"cover"`
	Backdrop string  `json:"backdrop,omitempty"` // 横图(16:9), 详情页 hero 背景用
	Cid      int64   `json:"cid"`
	Pid      int64   `json:"pid"`
	CName    string  `json:"cName"`
	SubTitle string  `json:"subTitle"`
	Actor    string  `json:"actor"`
	Director string  `json:"director"`
	Area     string  `json:"area"`
	Language string  `json:"language"`
	Year     int     `json:"year"`
	ClassTag string  `json:"classTag"`
	Remarks  string  `json:"remarks"`
	State    string  `json:"state"`
	DbScore  float64 `json:"dbScore"`
	// PubDate 上映日期(ISO 前缀串, 空 = 源站未提供); HotRank 豆瓣榜位(0 = 不在榜),
	// 详情页据此显示「上映日期」与「豆瓣热门 No.N」。
	// HotBoard 榜位来源榜单中文名(如 "热门电影"), 展示成「豆瓣·热门电影 No.2」;
	// 同一部片会在多个集合出现(多分类各有 No.2), 光看位次分不清是哪个榜的。
	PubDate  string       `json:"pubDate,omitempty"`
	HotRank  int          `json:"hotRank,omitempty"`
	HotBoard string       `json:"hotBoard,omitempty"`
	Content  string       `json:"content"`
	PlayFrom []string     `json:"playFrom"`
	Sources  []PlaySource `json:"sources"`
}

func ToFilmDetail(d service.FilmDetailData) FilmDetail {
	m := d.Movie
	return FilmDetail{
		Mid: m.Mid, Name: m.Name, Cover: m.Cover, Backdrop: normBackdrop(m.Backdrop), Cid: m.Cid, Pid: m.Pid, CName: m.CName,
		SubTitle: m.SubTitle, Actor: m.Actor, Director: m.Director, Area: m.Area, Language: m.Language,
		Year: m.Year, ClassTag: m.ClassTag, Remarks: m.Remarks, State: m.State, DbScore: m.DbScore,
		PubDate: m.PubDate, HotRank: m.HotRank,
		HotBoard: douban.HotBoardLabel(m.Pid, m.HotBoard, m.HotRank),
		Content:  m.Content, PlayFrom: []string(m.PlayFrom), Sources: toSources(d.Sources),
	}
}

// FilmDetailResp /films/{mid} 响应。
type FilmDetailResp struct {
	Detail  FilmDetail `json:"detail"`
	Related []Card     `json:"related"`
}

// PlayInfoResp /films/{mid}/play 响应(契约: currentSource 为 string sourceId)。
type PlayInfoResp struct {
	Detail         FilmDetail `json:"detail"`
	Current        Episode    `json:"current"`
	CurrentSource  string     `json:"currentSource"`
	CurrentEpisode int        `json:"currentEpisode"`
	Related        []Card     `json:"related"`
}

// HomeRow 首页区块。
type HomeRow struct {
	Nav    NavCategory `json:"nav"`
	Latest []Card      `json:"latest"`
	Hot    []Card      `json:"hot"`
}

// NavCategory 导航分类(带子分类)。
type NavCategory struct {
	Id   int64  `json:"id"`
	Pid  int64  `json:"pid"`
	Name string `json:"name"`
	// Show 顶栏导航显示(仅一级有意义; tvshell 旧模型无此字段靠默认 true 兼容)。
	Show bool `json:"show"`
	// SidebarShow 侧边栏显示(一级+二级各自可设; 顶栏悬停下拉子分类也跟随此开关)。
	SidebarShow bool          `json:"sidebarShow"`
	Children    []NavCategory `json:"children,omitempty"`
}

func toNav(n *entity.CategoryNode) NavCategory {
	nc := NavCategory{Id: n.Id, Pid: n.Pid, Name: n.Name, Show: n.Show, SidebarShow: n.SidebarShow}
	for _, ch := range n.Children {
		nc.Children = append(nc.Children, toNav(ch))
	}
	return nc
}

func ToNavList(nodes []*entity.CategoryNode) []NavCategory {
	out := make([]NavCategory, 0, len(nodes))
	for _, n := range nodes {
		out = append(out, toNav(n))
	}
	return out
}

// HomeResp 首页。
type HomeResp struct {
	Categories []NavCategory `json:"categories"`
	// Hot 全站跨类别热榜(「🔥 热门榜单」行) —— 与 rows[].hot(该分类热榜)口径不同。
	Hot  []Card    `json:"hot"`
	Rows []HomeRow `json:"rows"`
}

func ToHome(h service.HomeData) HomeResp {
	r := HomeResp{Categories: ToNavList(h.Categories), Hot: ToCards(h.Hot)}
	for _, row := range h.Rows {
		r.Rows = append(r.Rows, HomeRow{
			Nav:    NavCategory{Id: row.Nav.Id, Pid: row.Nav.Pid, Name: row.Nav.Name},
			Latest: ToCards(row.Latest), Hot: ToCards(row.Hot),
		})
	}
	return r
}

// ClassifyResp 分类页各榜(含标题分类)。
// ScoredCount 为该分类有评分的影片总数; 为 0 时 score 必为空, 前端不渲染高分榜分区。
// recent(最近更新) 2026-11-07 下线撤字段 —— TV 旧 APK 模型带 emptyList 默认值 + 空段过滤, 优雅降级。
type ClassifyResp struct {
	Title *NavCategory `json:"title"`
	// News 已从分类页移除（2026-11-23）：「最近更新」按收录时间排序、无参考价值。
	// 字段与映射代码保留，先把出参屏蔽（json:"-"），需要恢复时改回 json:"news" 即可。
	News        []Card `json:"news"`
	Top         []Card `json:"top"`
	Score       []Card `json:"score"`
	ScoredCount int64  `json:"scoredCount"`
}

func ToClassify(c service.ClassifyData, title *entity.CategoryNode) ClassifyResp {
	r := ClassifyResp{
		News: ToCards(c.News), Top: ToCards(c.Top),
		Score: ToCards(c.Score), ScoredCount: c.ScoredCount,
	}
	if title != nil {
		nc := toNav(title)
		r.Title = &nc
	}
	return r
}

// Filters /categories/{pid}/filters 响应(直接复用 repository.FilterOptions 的 json 形状)。
type Filters = repository.FilterOptions
