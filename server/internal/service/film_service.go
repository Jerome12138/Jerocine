// Package service 编排业务(原 logic 单例搬入), 依赖 repository 端口 + cache 旁路。
package service

import (
	"context"
	"math"
	"sort"
	"strings"
	"time"

	"server/internal/cache"
	"server/internal/config"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/douban"
)

// 缓存 TTL(写入时 cache 包自动叠 ±10% 抖动)。
const (
	ttlHome     = 10 * time.Minute
	ttlClassify = 10 * time.Minute
	ttlDetail   = 24 * time.Hour
	ttlRelate   = 30 * time.Minute
	ttlTagOpts  = time.Hour
	ttlCatTree  = time.Hour
)

const relateCandidatePool = 200

// FilmService 影片读路径编排。
type FilmService struct {
	search   repository.SearchRepository
	movie    repository.MovieRepository
	play     repository.PlaySourceRepository
	category repository.CategoryRepository
	health   repository.SourceHealthRepository  // 读: 播放线路按延时排序(可空)
	sources  repository.CollectSourceRepository // 读: 播放源 tab 名用采集源维护的 name(可空)
	pages    config.PageSizes
}

func NewFilmService(s repository.SearchRepository, m repository.MovieRepository, p repository.PlaySourceRepository, c repository.CategoryRepository, health repository.SourceHealthRepository, sources repository.CollectSourceRepository, pages config.PageSizes) *FilmService {
	return &FilmService{search: s, movie: m, play: p, category: c, health: health, sources: sources, pages: pages}
}

// sourceNameMap 采集源 id → 维护的 name. 仓储缺省/出错 → 空表(退化为用 PlayFrom)。
func (s *FilmService) sourceNameMap(ctx context.Context) map[string]string {
	if s.sources == nil {
		return nil
	}
	list, err := s.sources.List(ctx, false)
	if err != nil {
		return nil
	}
	m := make(map[string]string, len(list))
	for _, cs := range list {
		if cs.Name != "" {
			m[cs.Id] = cs.Name
		}
	}
	return m
}

// CategoryTree 返回完整分类树(缓存)。
func (s *FilmService) CategoryTree(ctx context.Context) ([]*entity.CategoryNode, error) {
	tree, _, err := cache.GetOrLoad(ctx, cache.KeyCatTree, ttlCatTree, func(ctx context.Context) ([]*entity.CategoryNode, bool, error) {
		cats, err := s.category.All(ctx)
		if err != nil {
			return nil, false, err
		}
		return buildTree(cats), true, nil
	})
	return tree, err
}

// NavCategories 返回公开侧一级分类(影片可见口径)。
//
// 000037 三开关拆分后: 顶栏(show)/侧边栏(sidebarShow)的过滤下放到**消费端**——
// 公开 GET /categories 与首页都直出开关字段, web/TV 前端与 tvshell 各自按位过滤;
// 服务端只保留 filmVisible=false 的剔除(影片不可见 = 搜不到列不出, 分类入口本身
// 也不该出现)。子分类同样只滤 filmVisible。
func (s *FilmService) NavCategories(ctx context.Context) ([]*entity.CategoryNode, error) {
	tree, err := s.CategoryTree(ctx)
	if err != nil {
		return nil, err
	}
	var nav []*entity.CategoryNode
	for _, n := range tree {
		if !n.FilmVisible {
			continue
		}
		children := make([]*entity.CategoryNode, 0, len(n.Children))
		for _, ch := range n.Children {
			if ch.FilmVisible {
				children = append(children, ch)
			}
		}
		n.Children = children
		nav = append(nav, n)
	}
	return nav, nil
}

// PidCategory 按一级分类 pid 取分类节点(分类页标题用)。
func (s *FilmService) PidCategory(ctx context.Context, pid int64) (*entity.CategoryNode, error) {
	tree, err := s.CategoryTree(ctx)
	if err != nil {
		return nil, err
	}
	for _, n := range tree {
		if n.Id == pid {
			return n, nil
		}
	}
	return nil, nil
}

// Home 首页聚合(缓存)。
//
// 顶层 Hot 是**全站跨类别**热榜(热门榜单行); 各分类行的 Latest/Hot 仍是"该分类"的两份榜。
// 口径说明见 docs/榜单热度方案-2026-09-11.md §8.1①: 首页第一行曾因前端拼接缺陷退化成
// "第一个分类的热榜", 现由后端直接给全站混排结果, 前端不再拼。
func (s *FilmService) Home(ctx context.Context) (HomeData, error) {
	data, _, err := cache.GetOrLoad(ctx, cache.KeyHomeAgg, ttlHome, func(ctx context.Context) (HomeData, bool, error) {
		nav, err := s.NavCategories(ctx)
		if err != nil {
			return HomeData{}, false, err
		}
		topN := s.pages.Home
		pool := topN * 4 // 多取候选, 优先挑有封面的(避免首页各分类卡出现无图灰块)
		hotAll, err := s.search.TopHotAll(ctx, pool)
		if err != nil {
			return HomeData{}, false, err
		}
		hd := HomeData{Categories: nav, Hot: coverFirst(hotAll, topN)}
		for _, n := range nav {
			latest, err := s.search.TopByPidSorted(ctx, n.Id, repository.SortRecent, pool)
			if err != nil {
				return HomeData{}, false, err
			}
			hot, err := s.search.TopByPidSorted(ctx, n.Id, repository.SortHot, pool)
			if err != nil {
				return HomeData{}, false, err
			}
			hd.Rows = append(hd.Rows, HomeRow{Nav: n.Category, Latest: coverFirst(latest, topN), Hot: coverFirst(hot, topN)})
		}
		return hd, true, nil
	})
	return data, err
}

// coverFirst 把有封面的影片排前(无封面的排后补足), 取前 n 条 —— 让首页各分类 top 尽量带封面图。
func coverFirst(items []entity.MovieSearch, n int) []entity.MovieSearch {
	withCover := make([]entity.MovieSearch, 0, len(items))
	without := make([]entity.MovieSearch, 0, len(items))
	for _, it := range items {
		if it.Cover != "" {
			withCover = append(withCover, it)
		} else {
			without = append(without, it)
		}
	}
	out := append(withCover, without...)
	if n > 0 && len(out) > n {
		out = out[:n]
	}
	return out
}

// Classify 分类页各榜(缓存)。
//
// 三段口径(方案 §3.1 / §3.5): news=最新上线(year+pub_date, 超今年+1 的脏年份沉底, 见
// search_repo.orderLatestSQL)、top=该分类热度优先(hot_score)、score=高分榜(db_score 降序, 排除解说)。
// 原 recent=最近更新(update_stamp) 分区已于 2026-11-07 整体下线 —— update_stamp 是收录时间,
// 不具参考价值(用户拍板), 响应不再携带 recent。
// 高分榜的显示与否由**运行时探测**决定(该分类 db_score > 0 的条数为 0 则不返回该分区),
// 不用"体育/短剧/漫剧"这类分类白名单 —— 切源重建分类树后依然正确。
func (s *FilmService) Classify(ctx context.Context, pid int64) (ClassifyData, error) {
	data, _, err := cache.GetOrLoad(ctx, cache.KeyClassify(pid), ttlClassify, func(ctx context.Context) (ClassifyData, bool, error) {
		n := s.pages.Classify
		// 「最近更新」模块已从分类页移除（2026-11-23 用户决定）：此处**屏蔽**查询、代码保留，
		news, err := s.search.TopByPidSorted(ctx, pid, repository.SortLatest, n)
		if err != nil {
			return ClassifyData{}, false, err
		}
		top, err := s.search.TopByPidSorted(ctx, pid, repository.SortHot, n)
		if err != nil {
			return ClassifyData{}, false, err
		}
		scored, err := s.search.CountScoredByPid(ctx, pid)
		if err != nil {
			return ClassifyData{}, false, err
		}
		var score []entity.MovieSearch
		if scored > 0 {
			if score, err = s.search.TopScoreByPid(ctx, pid, n); err != nil {
				return ClassifyData{}, false, err
			}
		}
		return ClassifyData{News: news, Top: top, Score: score, ScoredCount: scored}, true, nil
	})
	return data, err
}

// Detail 影片详情 + 多源播放(缓存)。found=false 表示影片不存在。
func (s *FilmService) Detail(ctx context.Context, mid int64) (FilmDetailData, bool, error) {
	return cache.GetOrLoad(ctx, cache.KeyMovieDetail(mid), ttlDetail, func(ctx context.Context) (FilmDetailData, bool, error) {
		m, err := s.movie.GetByMid(ctx, mid)
		if err == domain.ErrMovieNotFound {
			return FilmDetailData{}, false, nil
		}
		if err != nil {
			return FilmDetailData{}, false, err
		}
		sources, err := s.assembleSources(ctx, m)
		if err != nil {
			return FilmDetailData{}, false, err
		}
		return FilmDetailData{Movie: *m, Sources: sources}, true, nil
	})
}

// SearchByMids 按 mid 批量取卡片读模型(单条 IN 查询)。
//
// 首页轮播位本身只存 mid + 图 + 标题, 评分/类型标签/榜位都在影片侧 ——
// 由调用方拿到生效位后一次性补齐(≤5 个 mid), 避免逐条查详情。
func (s *FilmService) SearchByMids(ctx context.Context, mids []int64) ([]entity.MovieSearch, error) {
	if len(mids) == 0 {
		return nil, nil
	}
	return s.search.GetByMids(ctx, mids)
}

// HotBoard 热榜页分页(不缓存: 维度组合多, 与 /films 同口径交给 nginx api_cache)。
// board 为空是全榜混排视图(按 hot_score, 枪版动态降级); 指定榜单是该榜视图(按榜位次)。
func (s *FilmService) HotBoard(ctx context.Context, board string, spec repository.FilterSpec, sort string, page repository.Page) (CardPage, error) {
	page = page.Normalize(s.pages.Filter)
	members, total, err := s.search.HotBoardPage(ctx, board, spec, sort, page)
	if err != nil {
		return CardPage{}, err
	}
	list := make([]entity.MovieSearch, len(members))
	for i := range members {
		m := members[i]
		// 仅单榜视图用"当前榜单"的榜/位次覆写代表榜, 前端角标与标题显示"该榜 No.X";
		// 全榜视图的 SBoard/SBRank 即代表榜本身(m.hot_board/m.hot_rank), 无需覆写。
		if board != "" {
			m.MovieSearch.HotBoard = m.SBoard
			m.MovieSearch.HotRank = m.SBRank
		}
		list[i] = m.MovieSearch
	}
	return CardPage{List: list, Total: total, Page: page}, nil
}

// HotBoardFilters 热榜筛选维度: 榜单固定来自豆瓣 8 榜, 年份/地区/语言由在榜影片聚合。
func (s *FilmService) HotBoardFilters(ctx context.Context) (*HotBoardFiltersData, error) {
	facets, err := s.search.HotBoardFilterFacets(ctx)
	if err != nil {
		return nil, err
	}
	boards := make([]BoardOption, 0, len(douban.Collections))
	for _, c := range douban.Collections {
		boards = append(boards, BoardOption{Value: c.Name, Label: c.Label})
	}
	return &HotBoardFiltersData{
		Boards: boards, Years: facets.Years, Areas: facets.Areas, Languages: facets.Languages, Pids: facets.Pids,
	}, nil
}

// BoardCandidates 每日算好的轮播候选(按 weight_pos 顺序, 已剔除软删/隐藏)。
// 快照为空(部署首日/刷新长期失败)时返回空切片, 调用方据此回退旧补位逻辑。
func (s *FilmService) BoardCandidates(ctx context.Context) ([]BoardCandidate, error) {
	rows, err := s.search.HotBoardCandidates(ctx)
	if err != nil {
		return nil, err
	}
	if len(rows) == 0 {
		return nil, nil
	}
	mids := make([]int64, len(rows))
	for i, r := range rows {
		mids[i] = r.Mid
	}
	films, err := s.search.GetByMids(ctx, mids)
	if err != nil {
		return nil, err
	}
	byMid := make(map[int64]entity.MovieSearch, len(films))
	for _, f := range films {
		byMid[f.Mid] = f
	}
	out := make([]BoardCandidate, 0, len(rows))
	for _, r := range rows {
		m, ok := byMid[r.Mid]
		if !ok {
			continue // 仓储已剔软删/隐藏, 此处双保险
		}
		out = append(out, BoardCandidate{
			MovieSearch: m, Board: r.Board, Rank: r.Rank, Score: r.Score, Guaranteed: r.Guaranteed,
		})
	}
	return out, nil
}

// Related 相关推荐(缓存 + 内存均匀抽样, 去 ORDER BY RAND)。found=false 表示影片不存在。
func (s *FilmService) Related(ctx context.Context, mid int64) ([]entity.MovieSearch, error) {
	cards, _, err := cache.GetOrLoad(ctx, cache.KeyRelate(mid), ttlRelate, func(ctx context.Context) ([]entity.MovieSearch, bool, error) {
		seedRow, err := s.search.GetByMid(ctx, mid)
		if err == domain.ErrNotFound {
			return []entity.MovieSearch{}, true, nil // 影片无检索行: 空推荐(仍缓存, 避免反复重算)
		}
		if err != nil {
			return nil, false, err
		}
		seed := repository.RelatedSeed{
			Mid: seedRow.Mid, Cid: seedRow.Cid, Name: relateName(seedRow.Name),
			ClassTag: seedRow.ClassTag, Area: seedRow.Area, Language: seedRow.Language,
		}
		cand, err := s.search.Related(ctx, seed, relateCandidatePool)
		if err != nil {
			return nil, false, err
		}
		return pickSpread(cand, s.pages.Home), true, nil
	})
	return cards, err
}

// Filter 多维筛选分页(不缓存: 组合维度多)。
func (s *FilmService) Filter(ctx context.Context, spec repository.FilterSpec, page repository.Page) (CardPage, error) {
	page = page.Normalize(s.pages.Filter)
	list, total, err := s.search.Filter(ctx, spec, page)
	if err != nil {
		return CardPage{}, err
	}
	return CardPage{List: list, Total: total, Page: page}, nil
}

// Search 关键字检索分页(FULLTEXT)。
func (s *FilmService) Search(ctx context.Context, keyword string, page repository.Page) (CardPage, error) {
	page = page.Normalize(s.pages.Search)
	list, total, err := s.search.SearchKeyword(ctx, keyword, repository.DeletedExclude, false, "", page)
	if err != nil {
		return CardPage{}, err
	}
	return CardPage{List: list, Total: total, Page: page}, nil
}

// ActorFilms 演员影片列表(2026-11-07 详情页演员名可点进入)。
// 自建口径: 本库 movie.actor(跨源采集聚合, 线上 9.3 万部有值)按人名精确归集 ——
// 不引第三方演员接口(cj.lziapi.com provide/actor 只是 lz 单源视角, 还得再做一层
// vod_id→mid 映射, 且把体验绑在第三方可用性上)。排序已在仓储按 hot_score → hits → mid
// 排好; 这里切片分页后按 mid 序重取卡片读模型(空行=读模型滞后/隐藏分类, 跳过)。
// 不缓存: 组合按演员名, 与 /films 同口径交给 nginx api_cache。
// ActorFacets 演员片单的筛选维度计数（年份 / 分类），供演员页筛选展示数量。
//
// 取数路径与列表一致：MidsByActor 拿 mid → 一次 SearchByMids 取回全部元数据 →
// 在内存里聚合。演员片单规模有限（通常 < 数百），无需新表或额外查询。
// 年份同样过 maxValidYear 口径（今年+1），避免脏年进入筛选项。
func (s *FilmService) ActorFacets(ctx context.Context, name string) ([]repository.YearFacet, []repository.CatFacet, error) {
	name = strings.TrimSpace(name)
	if name == "" {
		return []repository.YearFacet{}, []repository.CatFacet{}, nil
	}
	mids, err := s.movie.MidsByActor(ctx, name)
	if err != nil {
		return nil, nil, err
	}
	if len(mids) == 0 {
		return []repository.YearFacet{}, []repository.CatFacet{}, nil
	}
	rows, err := s.SearchByMids(ctx, mids)
	if err != nil {
		return nil, nil, err
	}
	maxYear := time.Now().Year() + 1
	yearCnt := map[int]int{}
	catCnt := map[int64]int{}
	for _, r := range rows {
		if r.Year > 0 && r.Year <= maxYear {
			yearCnt[r.Year]++
		}
		if r.Pid > 0 {
			catCnt[r.Pid]++
		}
	}
	years := make([]repository.YearFacet, 0, len(yearCnt))
	for y, c := range yearCnt {
		years = append(years, repository.YearFacet{Year: y, Count: c})
	}
	sort.Slice(years, func(i, j int) bool { return years[i].Year > years[j].Year })
	cats := make([]repository.CatFacet, 0, len(catCnt))
	for pid, c := range catCnt {
		cats = append(cats, repository.CatFacet{Pid: pid, Count: c})
	}
	sort.Slice(cats, func(i, j int) bool { return cats[i].Count > cats[j].Count })
	return years, cats, nil
}

func (s *FilmService) ActorFilms(ctx context.Context, name string, year int, pid int64, page repository.Page) (CardPage, error) {
	page = page.Normalize(s.pages.Filter)
	name = strings.TrimSpace(name)
	if name == "" {
		return CardPage{List: []entity.MovieSearch{}, Page: page}, nil
	}
	mids, err := s.movie.MidsByActor(ctx, name)
	if err != nil {
		return CardPage{}, err
	}
	// 演员页筛选：year / pid（一次 SearchByMids 取回元数据后在内存过滤，片单规模有限）
	if year > 0 || pid > 0 {
		rows, ferr := s.SearchByMids(ctx, mids)
		if ferr != nil {
			return CardPage{}, ferr
		}
		keepSet := make(map[int64]bool, len(rows))
		for _, r := range rows {
			if year > 0 && r.Year != year {
				continue
			}
			if pid > 0 && r.Pid != pid {
				continue
			}
			keepSet[r.Mid] = true
		}
		kept := make([]int64, 0, len(keepSet))
		for _, mid := range mids {
			if keepSet[mid] {
				kept = append(kept, mid)
			}
		}
		mids = kept
	}
	total := int64(len(mids))
	start := page.Offset()
	if start >= len(mids) {
		return CardPage{List: []entity.MovieSearch{}, Total: total, Page: page}, nil
	}
	end := start + page.Limit()
	if end > len(mids) {
		end = len(mids)
	}
	pageMids := mids[start:end]
	list, err := s.SearchByMids(ctx, pageMids)
	if err != nil {
		return CardPage{}, err
	}
	byMid := make(map[int64]entity.MovieSearch, len(list))
	for _, m := range list {
		byMid[m.Mid] = m
	}
	out := make([]entity.MovieSearch, 0, len(pageMids))
	for _, mid := range pageMids {
		if m, ok := byMid[mid]; ok {
			out = append(out, m)
		}
	}
	return CardPage{List: out, Total: total, Page: page}, nil
}

// TagOptions 7 维筛选标签(缓存)。
func (s *FilmService) TagOptions(ctx context.Context, pid int64) (*repository.FilterOptions, error) {
	opts, _, err := cache.GetOrLoad(ctx, cache.KeyTagOpts(pid), ttlTagOpts, func(ctx context.Context) (*repository.FilterOptions, bool, error) {
		o, err := s.search.TagOptions(ctx, pid)
		if err != nil {
			return nil, false, err
		}
		return o, true, nil
	})
	return opts, err
}

// playLine 带源标识的播放线路(供按播放延时排序)。
//
// 除出参外还留着**择优判据**用到的行级字段（MatchKey / DupCopy / UpdatedAt）：
// 同一 (站点, playFrom) 可能对应多行源，出参只能留一条，得能判断该留哪条。
type playLine struct {
	View      PlaySourceView
	SiteId    string
	MatchKey  string
	DupCopy   int8
	UpdatedAt int64
}

// assembleSources 组合多源播放: 主站(按 mid) + 各附属站(按 match_key 命中), 按 (siteId, playFrom) 去重,
// 再排序 —— 按实测播放延时升序, 未测的源排末尾(默认线路最快;
// 与主站解耦)。用户仍可在播放页手动切到任意源。
func (s *FilmService) assembleSources(ctx context.Context, m *entity.Movie) ([]PlaySourceView, error) {
	rows, err := s.play.ListByMid(ctx, m.Mid)
	if err != nil {
		return nil, err
	}
	keys := []string{domain.GenerateHashKey(m.Name)}
	if m.DbId > 0 {
		keys = append(keys, domain.GenerateHashKey(m.DbId))
	}
	matched, err := s.play.GetByMatchKeys(ctx, "", keys)
	if err != nil {
		return nil, err
	}
	nameMap := s.sourceNameMap(ctx)
	// selfKeys = 本片自身的键（hash(片名) / hash(豆瓣ID)）：match_key 落在其中的行才是「真身」。
	selfKeys := make(map[string]struct{}, len(keys))
	for _, k := range keys {
		selfKeys[k] = struct{}{}
	}
	slot := make(map[string]int) // dedup(site+playFrom) → lines 下标
	lines := make([]playLine, 0, len(rows)+len(matched))
	add := func(ps entity.MoviePlaySource) {
		dedup := ps.SiteId + "\x00" + ps.PlayFrom
		// tab 名优先用采集源维护的 name(按 siteId), 缺省回退到 play_from 原始标识
		name := ps.PlayFrom
		if nm := nameMap[ps.SiteId]; nm != "" {
			name = nm
		}
		line := playLine{
			View: PlaySourceView{
				Id: ps.SiteId + ":" + ps.PlayFrom, Name: name, Episodes: ps.Episodes,
			},
			SiteId:    ps.SiteId,
			MatchKey:  ps.MatchKey,
			DupCopy:   ps.DupCopy,
			UpdatedAt: ps.UpdatedAt,
		}
		if i, ok := slot[dedup]; ok {
			// 同 (站点, playFrom) 多行**必须择优**，见 playLineBetter 的长注释。
			if playLineBetter(line, lines[i], selfKeys) {
				lines[i] = line
			}
			return
		}
		slot[dedup] = len(lines)
		lines = append(lines, line)
	}
	for _, r := range rows {
		add(r)
	}
	for _, r := range matched {
		add(r)
	}
	// P1-1b（2026-11-10）：给每个源挂上"每集 epid"（来自派生表 movie_episode_epid）。
	// 未装配 / 未派生 / 查库失败 ⇒ 留空 ⇒ 出参不带 epid ⇒ 端侧回退实时解析（与改动前一致）。
	//
	// 只取**被采纳行**的 match_key：此前取 rows+matched 全部（含被去重丢弃的孤儿行），
	// 而 epids 以 `Id = 站点:playFrom` 为键 ⇒ 孤儿行（集数少）会覆盖真身的 epid 列表，
	// 与出参 episodes 长度不齐 ⇒ 挂 epid 时越界即丢（回退实时解析，内容本身仍正确但白查一次）。
	epKeys := make([]string, 0, len(lines))
	for _, l := range lines {
		if l.MatchKey != "" {
			epKeys = append(epKeys, l.MatchKey)
		}
	}
	epids := lookupEpidsBatched(ctx, epKeys)
	sortPlayLines(lines, s.playLatencyMap(ctx))
	out := make([]PlaySourceView, len(lines))
	for i := range lines {
		out[i] = lines[i].View
		if m, ok := epids[out[i].Id]; ok {
			eps := make([]string, len(out[i].Episodes))
			for j := range out[i].Episodes {
				eps[j] = m[j]
			}
			out[i].Epids = eps
		}
	}
	return out, nil
}

// playLatencyMap 各源抽样播放延时(0/未测的源不入表 → 排末尾)。健康仓储缺省/出错 → 空表(退化为原序)。
func (s *FilmService) playLatencyMap(ctx context.Context) map[string]int64 {
	if s.health == nil {
		return nil
	}
	hs, err := s.health.List(ctx)
	if err != nil {
		return nil
	}
	m := make(map[string]int64, len(hs))
	for _, h := range hs {
		if h.PlayLatencyMs > 0 {
			m[h.SourceId] = h.PlayLatencyMs
		}
	}
	return m
}

// playLineBetter 同 (站点, playFrom) 有多行时，判断 a 是否该顶替 b。
//
// 为什么必须择优：movie_play_source 的唯一键是 `(site_id, match_key, play_from)`，
// 含 match_key ⇒ 同一站的同一部片因**上游标题变体**可留下多行，而它们共享同一个
// (站点, playFrom) 去重键。此前是「先到先得」，而 `ListByMid` 无 ORDER BY、走 idx_mid
// 按 id 升序返回 ⇒ **老行稳定先到并占位**，新行被判重复丢弃。
//
// 实测（2026-12-10，mid=155858 现在就出发第4季）：src_lz 有两条 lzm3u8 行——
// 一条 2 集（match_key=hash(「现在就出发第四季」)，上游早期标题，停在 11-25）、
// 一条 92 集（match_key=hash(「现在就出发第4季」)=片名键，更新到 12-10）。
// 出参只剩 2 集，而其它 8 个源都是 70~103 集。
//
// 判据优先级（越靠前越可靠）：
//  1. **match_key 是否本片自身键**（hash(片名) / hash(豆瓣ID)）—— 最可靠：
//     它同时覆盖「标题变体孤儿」与「同站被错误关联进来的另一部片」（后者两条 dup_copy
//     都是 0，靠 dup_copy 区分不了；例如 mid=166550「文武」下挂着「文武2026」8 集）。
//  2. `dup_copy` 小者优先（0=片名键主份、1=豆瓣键副本）—— 与 ① 一致但覆盖面更广。
//  3. 集数多者优先 —— 覆盖「键都对但一方是残缺快照」。
//  4. 更新时间新者优先 —— 兜底。
//
// 不做「按集数最大」单判据：那会把「文武2026」的 8 集挂到「文武」下（串片）。
func playLineBetter(a, b playLine, selfKeys map[string]struct{}) bool {
	_, aSelf := selfKeys[a.MatchKey]
	_, bSelf := selfKeys[b.MatchKey]
	if aSelf != bSelf {
		return aSelf
	}
	if a.DupCopy != b.DupCopy {
		return a.DupCopy < b.DupCopy
	}
	if len(a.View.Episodes) != len(b.View.Episodes) {
		return len(a.View.Episodes) > len(b.View.Episodes)
	}
	return a.UpdatedAt > b.UpdatedAt
}

// sortPlayLines 按抽样播放延时升序稳定排序(并列保留主站在前的原序, 未测的源排末尾)。纯函数, 便于单测。
func sortPlayLines(lines []playLine, lat map[string]int64) {
	sort.SliceStable(lines, func(i, j int) bool {
		return effPlayLat(lat[lines[i].SiteId]) < effPlayLat(lat[lines[j].SiteId])
	})
}

func effPlayLat(v int64) int64 {
	if v <= 0 {
		return math.MaxInt64
	}
	return v
}

// buildTree 把扁平分类行装配成树(输入按 sort,id 有序 → 输出保持稳定顺序)。
func buildTree(cats []entity.Category) []*entity.CategoryNode {
	byId := make(map[int64]*entity.CategoryNode, len(cats))
	for i := range cats {
		c := cats[i]
		byId[c.Id] = &entity.CategoryNode{Category: c}
	}
	var roots []*entity.CategoryNode
	for i := range cats {
		n := byId[cats[i].Id]
		if cats[i].Pid == 0 {
			roots = append(roots, n)
		} else if p := byId[cats[i].Pid]; p != nil {
			p.Children = append(p.Children, n)
		}
	}
	return roots
}

// pickSpread 在候选里均匀间隔取 n 个(候选顺序无意义, 间隔取样避免聚集)。
func pickSpread(list []entity.MovieSearch, n int) []entity.MovieSearch {
	if n <= 0 {
		n = 14
	}
	if len(list) <= n {
		return list
	}
	step := len(list) / n
	if step < 1 {
		step = 1
	}
	out := make([]entity.MovieSearch, 0, n)
	for i := 0; i < len(list) && len(out) < n; i += step {
		out = append(out, list[i])
	}
	return out
}

// relateName 截取片名主干作为相似匹配条件(去季/数字/剧场版等)。
func relateName(name string) string {
	if i := strings.IndexAny(name, " 第"); i > 0 {
		return name[:i]
	}
	return name
}
