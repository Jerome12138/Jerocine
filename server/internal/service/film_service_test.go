package service

import (
	"context"
	"testing"

	"github.com/alicebob/miniredis/v2"
	"github.com/redis/go-redis/v9"

	"server/internal/cache"
	"server/internal/config"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// ---- 内存假仓储(嵌入接口, 只覆写被测方法; 未覆写方法被调用会 nil panic, 起到"未预期调用"断言) ----

type fakeSearch struct {
	repository.SearchRepository
	topCalls int
	rows     []entity.MovieSearch
	hotAll   []entity.MovieSearch           // 全站跨类别热榜(首页顶层 hot)
	scoreRow []entity.MovieSearch           // 高分榜
	scored   int64                          // 该分类有评分的影片数
	cands    []repository.HotBoardCandidate // 轮播候选快照(空=快照缺失, 走 home 回退)
}

// HotBoardCandidates 轮播候选快照; 默认空 → BannerService 回退到首页分区补位。
func (f *fakeSearch) HotBoardCandidates(_ context.Context) ([]repository.HotBoardCandidate, error) {
	return f.cands, nil
}

func (f *fakeSearch) TopByPidSorted(_ context.Context, _ int64, _ repository.ClassifySort, limit int) ([]entity.MovieSearch, error) {
	f.topCalls++
	if len(f.rows) > limit {
		return f.rows[:limit], nil
	}
	return f.rows, nil
}

func (f *fakeSearch) TopHotAll(_ context.Context, limit int) ([]entity.MovieSearch, error) {
	if f.hotAll == nil {
		return nil, nil
	}
	if len(f.hotAll) > limit {
		return f.hotAll[:limit], nil
	}
	return f.hotAll, nil
}

func (f *fakeSearch) TopScoreByPid(_ context.Context, _ int64, limit int) ([]entity.MovieSearch, error) {
	if len(f.scoreRow) > limit {
		return f.scoreRow[:limit], nil
	}
	return f.scoreRow, nil
}

func (f *fakeSearch) CountScoredByPid(_ context.Context, _ int64) (int64, error) {
	return f.scored, nil
}

type fakeMovie struct {
	repository.MovieRepository
	m         *entity.Movie
	actorMids []int64         // MidsByActor 返回(热度序全量)
	dbIds     map[int64]int64 // DbIdsByMids 返回(源数统计豆瓣键用)
}

func (f *fakeMovie) GetByMid(_ context.Context, mid int64) (*entity.Movie, error) {
	if f.m == nil || f.m.Mid != mid {
		return nil, domain.ErrMovieNotFound
	}
	return f.m, nil
}

func (f *fakeMovie) MidsByActor(context.Context, string) ([]int64, error) {
	return f.actorMids, nil
}

func (f *fakeMovie) DbIdsByMids(_ context.Context, mids []int64) (map[int64]int64, error) {
	out := make(map[int64]int64, len(mids))
	for _, mid := range mids {
		if id, ok := f.dbIds[mid]; ok {
			out[mid] = id
		}
	}
	return out, nil
}

type fakePlay struct {
	repository.PlaySourceRepository
	byMid   []entity.MoviePlaySource
	matched []entity.MoviePlaySource
}

func (f *fakePlay) ListByMid(context.Context, int64) ([]entity.MoviePlaySource, error) {
	return f.byMid, nil
}
func (f *fakePlay) GetByMatchKeys(context.Context, string, []string) ([]entity.MoviePlaySource, error) {
	return f.matched, nil
}

type fakeCategory struct {
	repository.CategoryRepository
	cats []entity.Category
}

func (f *fakeCategory) All(context.Context) ([]entity.Category, error) { return f.cats, nil }

func setupCache(t *testing.T) {
	t.Helper()
	mr, err := miniredis.Run()
	if err != nil {
		t.Fatalf("miniredis: %v", err)
	}
	t.Cleanup(mr.Close)
	rdb := redis.NewClient(&redis.Options{Addr: mr.Addr()})
	cache.Init(rdb, rdb)
}

func newFilmService(s repository.SearchRepository, m repository.MovieRepository, p repository.PlaySourceRepository, c repository.CategoryRepository) *FilmService {
	return NewFilmService(s, m, p, c, nil, nil, config.PageSizes{Home: 14, Classify: 21, Filter: 49, Search: 10})
}

func TestSortPlayLines(t *testing.T) {
	lines := []playLine{
		{View: PlaySourceView{Id: "a:line"}, SiteId: "a"},
		{View: PlaySourceView{Id: "b:line"}, SiteId: "b"},
		{View: PlaySourceView{Id: "c:line"}, SiteId: "c"}, // 0 → 未知
		{View: PlaySourceView{Id: "d:line"}, SiteId: "d"}, // 缺省 → 未知
	}
	sortPlayLines(lines, map[string]int64{"a": 300, "b": 50, "c": 0})
	got := []string{lines[0].SiteId, lines[1].SiteId, lines[2].SiteId, lines[3].SiteId}
	want := []string{"b", "a", "c", "d"} // 升序; 未知 c/d 排末尾并保持原序
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("order = %v, want %v", got, want)
		}
	}
}

func TestSortPlayLines_EmptyMap(t *testing.T) {
	lines := []playLine{
		{View: PlaySourceView{Id: "x:1"}, SiteId: "x"},
		{View: PlaySourceView{Id: "y:1"}, SiteId: "y"},
	}
	sortPlayLines(lines, nil) // 健康仓储缺省 → 保持原序(主站在前)
	if lines[0].SiteId != "x" || lines[1].SiteId != "y" {
		t.Fatalf("empty map should preserve order, got %v", []string{lines[0].SiteId, lines[1].SiteId})
	}
}

// 播放线路按抽样延时纯升序(服务端过滤下线后不再有可达性惩罚), 未测(0)排末尾。
func TestSortPlayLines_LatencyOrder(t *testing.T) {
	lines := []playLine{
		{View: PlaySourceView{Id: "a:line"}, SiteId: "a"},
		{View: PlaySourceView{Id: "b:line"}, SiteId: "b"},
		{View: PlaySourceView{Id: "c:line"}, SiteId: "c"},
	}
	sortPlayLines(lines, map[string]int64{"a": 300, "b": 50, "c": 0})
	got := []string{lines[0].SiteId, lines[1].SiteId, lines[2].SiteId}
	want := []string{"b", "a", "c"} // c 未测 → MaxInt64 殿后
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("order = %v, want %v", got, want)
		}
	}
}

// fakeCollectSource 仅实现本测用到的 List, 其余端口方法 panic 防误用。
type fakeCollectSource struct {
	list []entity.CollectSource
	err  error
}

func (f *fakeCollectSource) List(context.Context, bool) ([]entity.CollectSource, error) {
	return f.list, f.err
}
func (f *fakeCollectSource) Get(context.Context, string) (*entity.CollectSource, error) {
	panic("unused")
}
func (f *fakeCollectSource) ExistsByUri(context.Context, string, string) (bool, error) {
	panic("unused")
}
func (f *fakeCollectSource) Upsert(context.Context, *entity.CollectSource) error { panic("unused") }
func (f *fakeCollectSource) Delete(context.Context, string) error                { panic("unused") }

func TestSourceNameMap(t *testing.T) {
	// 仓储为空 → nil(退化用 play_from)
	svc := NewFilmService(nil, nil, nil, nil, nil, nil, config.PageSizes{})
	if m := svc.sourceNameMap(context.Background()); m != nil {
		t.Fatalf("nil sources repo should yield nil map, got %v", m)
	}

	// 出错 → nil
	svcErr := NewFilmService(nil, nil, nil, nil, nil, &fakeCollectSource{err: context.DeadlineExceeded}, config.PageSizes{})
	if m := svcErr.sourceNameMap(context.Background()); m != nil {
		t.Fatalf("repo error should yield nil map, got %v", m)
	}

	// 正常 → id→name, 空 name 跳过
	svcOk := NewFilmService(nil, nil, nil, nil, nil, &fakeCollectSource{list: []entity.CollectSource{
		{Id: "s1", Name: "极速线路"},
		{Id: "s2", Name: ""}, // 空名跳过
		{Id: "s3", Name: "备用线路"},
	}}, config.PageSizes{})
	m := svcOk.sourceNameMap(context.Background())
	if m["s1"] != "极速线路" || m["s3"] != "备用线路" {
		t.Fatalf("name map wrong: %v", m)
	}
	if _, ok := m["s2"]; ok {
		t.Fatalf("empty name should be skipped, got %v", m)
	}
}

func TestHome_CacheAsideAndCompose(t *testing.T) {
	setupCache(t)
	fs := &fakeSearch{
		rows:   []entity.MovieSearch{{Mid: 1, Name: "A", Cover: "c1"}, {Mid: 2, Name: "B"}},
		hotAll: []entity.MovieSearch{{Mid: 9, Name: "跨类热片", Cover: "c9"}},
	}
	fc := &fakeCategory{cats: []entity.Category{
		{Id: 1, Pid: 0, Name: "电影", Show: true, SidebarShow: true, FilmVisible: true},
		{Id: 11, Pid: 1, Name: "动作", Show: true, SidebarShow: true, FilmVisible: true},
	}}
	svc := newFilmService(fs, &fakeMovie{}, &fakePlay{}, fc)

	hd, err := svc.Home(context.Background())
	if err != nil {
		t.Fatalf("Home err: %v", err)
	}
	if len(hd.Categories) != 1 || hd.Categories[0].Name != "电影" {
		t.Fatalf("nav categories: %+v", hd.Categories)
	}
	if len(hd.Rows) != 1 || len(hd.Rows[0].Latest) == 0 {
		t.Fatalf("home rows: %+v", hd.Rows)
	}
	// 顶层 Hot 必须是**全站混排**那份(TopHotAll), 不是某个分类的行内 hot
	if len(hd.Hot) != 1 || hd.Hot[0].Mid != 9 {
		t.Fatalf("home top-level hot 应取自 TopHotAll: %+v", hd.Hot)
	}
	callsAfterFirst := fs.topCalls // 1 nav × (latest+hot) = 2

	// 第二次应命中缓存, 不再触发 repo
	if _, err := svc.Home(context.Background()); err != nil {
		t.Fatalf("Home2 err: %v", err)
	}
	if fs.topCalls != callsAfterFirst {
		t.Fatalf("second Home should hit cache, topCalls %d → %d", callsAfterFirst, fs.topCalls)
	}
}

// TestClassify_ScoreBoardGatedByScoredCount 高分榜分区由"该分类有评分的条数"决定:
// 探测到 0 条就不返回(前端隐藏入口), 省掉一次无用查询。
func TestClassify_ScoreBoardGatedByScoredCount(t *testing.T) {
	setupCache(t)
	fs := &fakeSearch{
		rows:     []entity.MovieSearch{{Mid: 1, Name: "A"}},
		scoreRow: []entity.MovieSearch{{Mid: 2, Name: "高分片", DbScore: 9.1}},
	}
	svc := newFilmService(fs, &fakeMovie{}, &fakePlay{}, &fakeCategory{})

	// 无评分分类(pid=36): 不查高分榜
	fs.scored = 0
	d, err := svc.Classify(context.Background(), 36)
	if err != nil {
		t.Fatalf("Classify err: %v", err)
	}
	if d.ScoredCount != 0 || len(d.Score) != 0 {
		t.Fatalf("无评分分类不该返回高分榜: %+v", d)
	}

	// 有评分分类(pid=1, 缓存键按 pid 区分, 与上例互不干扰): 返回高分榜
	fs.scored = 27231
	d2, err := svc.Classify(context.Background(), 1)
	if err != nil {
		t.Fatalf("Classify2 err: %v", err)
	}
	if d2.ScoredCount != 27231 || len(d2.Score) != 1 || d2.Score[0].Mid != 2 {
		t.Fatalf("有评分分类应返回高分榜: %+v", d2)
	}
}

func TestDetail_FoundAndNotFound(t *testing.T) {
	setupCache(t)
	mv := &entity.Movie{Mid: 7, Name: "复仇者联盟", Cid: 11, Pid: 1, DbId: 100}
	fp := &fakePlay{
		byMid:   []entity.MoviePlaySource{{SiteId: "src_lz", PlayFrom: "lzm3u8", Mid: ptr(int64(7)), Episodes: entity.EpisodeList{{Episode: "01", Link: "u1"}}}},
		matched: []entity.MoviePlaySource{{SiteId: "src_sn", PlayFrom: "snm3u8", Episodes: entity.EpisodeList{{Episode: "01", Link: "u2"}}}},
	}
	svc := newFilmService(&fakeSearch{}, &fakeMovie{m: mv}, fp, &fakeCategory{})

	d, found, err := svc.Detail(context.Background(), 7)
	if err != nil || !found {
		t.Fatalf("Detail found: found=%v err=%v", found, err)
	}
	if d.Movie.Mid != 7 || len(d.Sources) != 2 {
		t.Fatalf("detail compose: %+v", d)
	}

	_, found, err = svc.Detail(context.Background(), 999)
	if err != nil || found {
		t.Fatalf("missing movie should be not-found: found=%v err=%v", found, err)
	}
}

func ptr[T any](v T) *T { return &v }

// TestNavCategories_FilmVisibleOnly 公开分类只按影片可见性剔除(000037 三开关拆分):
// 顶栏(show)/侧边栏(sidebarShow)的过滤下放消费端, 服务端只滤 filmVisible=false
// (影片不可见 = 分类入口也不该出现); 子分类同样只滤 filmVisible。
func TestNavCategories_FilmVisibleOnly(t *testing.T) {
	setupCache(t)
	fs := &fakeSearch{}
	fc := &fakeCategory{cats: []entity.Category{
		{Id: 1, Pid: 0, Name: "顶栏隐侧栏显", Show: false, SidebarShow: true, FilmVisible: true},
		{Id: 2, Pid: 0, Name: "影片不可见", Show: true, SidebarShow: true, FilmVisible: false},
		{Id: 3, Pid: 0, Name: "全开", Show: true, SidebarShow: true, FilmVisible: true},
		{Id: 31, Pid: 3, Name: "侧栏隐子类", Show: true, SidebarShow: false, FilmVisible: true},
		{Id: 32, Pid: 3, Name: "影片不可见子类", Show: true, SidebarShow: true, FilmVisible: false},
	}}
	svc := newFilmService(fs, &fakeMovie{}, &fakePlay{}, fc)

	nav, err := svc.NavCategories(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(nav) != 2 {
		t.Fatalf("影片不可见顶级(2)应被剔除, 剩 1/3: %+v", nav)
	}
	byId := map[int64]*entity.CategoryNode{}
	for _, n := range nav {
		byId[n.Id] = n
	}
	if _, ok := byId[2]; ok {
		t.Fatal("filmVisible=false 顶级不应出现在公开分类")
	}
	if len(byId[3].Children) != 1 || byId[3].Children[0].Id != 31 {
		t.Fatalf("子分类只滤 filmVisible: %+v", byId[3].Children)
	}
}

// ActorFilms 分页: 仓储按热度序给全量 mid, service 切片后按 mid 序取卡片;
// 读模型缺行(隐藏分类/滞后)跳过但序不变; 空名短路返回空表。
func TestActorFilms_PaginationAndOrder(t *testing.T) {
	fs := &fakeSearch{rows: []entity.MovieSearch{
		{Mid: 1, Name: "甲片"}, {Mid: 3, Name: "丙片"}, {Mid: 4, Name: "丁片"}, // mid=2 读模型缺行
	}}
	fm := &fakeMovie{actorMids: []int64{1, 2, 3, 4}}
	svc := newFilmService(fs, fm, nil, nil)

	cp, err := svc.ActorFilms(context.Background(), "沈腾", 0, 0, repository.Page{Current: 1, Size: 2})
	if err != nil {
		t.Fatal(err)
	}
	// 第 1 页 = mids[1,2]; 2 无读模型行 → 只剩 [1]
	if cp.Total != 4 || len(cp.List) != 1 || cp.List[0].Mid != 1 {
		t.Fatalf("第 1 页应为 [1](mid=2 缺读模型行跳过), total=4: %+v", cp)
	}

	cp2, err := svc.ActorFilms(context.Background(), "沈腾", 0, 0, repository.Page{Current: 2, Size: 2})
	if err != nil {
		t.Fatal(err)
	}
	if cp2.Total != 4 || len(cp2.List) != 2 || cp2.List[0].Mid != 3 || cp2.List[1].Mid != 4 {
		t.Fatalf("第 2 页应为 [3,4]: %+v", cp2)
	}

	cp3, err := svc.ActorFilms(context.Background(), "沈腾", 0, 0, repository.Page{Current: 99, Size: 2})
	if err != nil {
		t.Fatal(err)
	}
	if cp3.Total != 4 || len(cp3.List) != 0 {
		t.Fatalf("越界页应为空表: %+v", cp3)
	}

	empty, err := svc.ActorFilms(context.Background(), "   ", 0, 0, repository.Page{})
	if err != nil || len(empty.List) != 0 {
		t.Fatalf("空名应短路返回空表: %+v / %v", empty, err)
	}
}

// ---- 同 (站点, playFrom) 多行源的去重择优（2026-12-10 线上缺陷回归） ----
//
// 现象：mid=155858「现在就出发第4季」在 src_lz 只剩 2 集，而库里该站另有一行 92 集。
// 根因：唯一键含 match_key（上游标题变体「第四季」→「第4季」会留孤儿行），
// 而 assembleSources 当时按「先到先得」去重、ListByMid 又无 ORDER BY（idx_mid 按 id 升序）
// ⇒ 老孤儿行稳定先到占位，新行被判重复丢弃。

func epsN(n int) entity.EpisodeList {
	out := make(entity.EpisodeList, 0, n)
	for i := 0; i < n; i++ {
		out = append(out, entity.Episode{Episode: "e", Link: "u"})
	}
	return out
}

func TestPlayLineBetter_priority(t *testing.T) {
	nameKey := domain.GenerateHashKey("现在就出发第4季")
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	self := map[string]struct{}{nameKey: {}}

	mk := func(key string, dup int8, n int, upd int64) playLine {
		return playLine{
			View:      PlaySourceView{Episodes: epsN(n)},
			MatchKey:  key,
			DupCopy:   dup,
			UpdatedAt: upd,
		}
	}

	// ① 本片自身键优先于「集数多」：孤儿 99 集也压不过真身 2 集（防串片）。
	if !playLineBetter(mk(nameKey, 0, 2, 1), mk(oldKey, 1, 99, 999), self) {
		t.Fatal("本片键的行必须优先（即使对方集数更多）")
	}
	// ② 都非自身键时，dup_copy 小者优先。
	other := map[string]struct{}{}
	if !playLineBetter(mk("x", 0, 2, 1), mk("y", 1, 99, 999), other) {
		t.Fatal("非自身键时应按 dup_copy 主份优先")
	}
	// ③ 键与 dup_copy 都相同 → 集数多者优先。
	if !playLineBetter(mk("x", 0, 92, 1), mk("x", 0, 2, 999), other) {
		t.Fatal("同键同 dup_copy 时应选集数多的")
	}
	// ④ 集数相同 → 更新时间新者优先。
	if !playLineBetter(mk("x", 0, 5, 200), mk("x", 0, 5, 100), other) {
		t.Fatal("集数相同时应选更新更晚的")
	}
	// ⑤ 完全等价 → 保留先到（返回 false）。
	if playLineBetter(mk("x", 0, 5, 100), mk("x", 0, 5, 100), other) {
		t.Fatal("完全等价时应保留先到的")
	}
}

// 端到端：孤儿行先到、真身行后到 → 出参必须是真身的 92 集，且 epid 只按真身键查。
func TestAssembleSources_prefersSelfKeyOverOrphan(t *testing.T) {
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季", DbId: 37816990}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")

	var asked []string
	prev := epidLookupFn
	epidLookupFn = func(_ context.Context, keys []string) (map[string]map[int]string, error) {
		asked = append(asked, keys...)
		return nil, nil
	}
	t.Cleanup(func() { epidLookupFn = prev })

	orphan := entity.MoviePlaySource{
		Id: 1, SiteId: "src_lz", PlayFrom: "lzm3u8", MatchKey: oldKey,
		DupCopy: 1, Episodes: epsN(2), UpdatedAt: 100,
	}
	real := entity.MoviePlaySource{
		Id: 2, SiteId: "src_lz", PlayFrom: "lzm3u8", MatchKey: nameKey,
		DupCopy: 0, Episodes: epsN(92), UpdatedAt: 200,
	}
	// 故意让孤儿行排在前面 —— 复现 idx_mid 的 id 升序。
	p := &fakePlay{byMid: []entity.MoviePlaySource{orphan, real}}

	svc := newFilmService(&fakeSearch{}, &fakeMovie{}, p, &fakeCategory{})
	got, err := svc.assembleSources(context.Background(), m)
	if err != nil {
		t.Fatalf("assembleSources: %v", err)
	}
	if len(got) != 1 {
		t.Fatalf("同 (站, from) 应只出一个源, got %d 个: %+v", len(got), got)
	}
	if n := len(got[0].Episodes); n != 92 {
		t.Fatalf("应选真身行的 92 集, got %d 集（孤儿行 2 集被选中 = 线上缺陷复现）", n)
	}
	if len(asked) != 1 || asked[0] != nameKey {
		t.Fatalf("epid 只应按被采纳行的键查, got %v（期望 [%s]）", asked, nameKey)
	}
}

// 同 mid 挂了两部不同片时（两条 dup_copy 都是 0），本片键仍应选中正确那条。
// 实例：mid=166550「文武」下另挂着「文武2026」8 集 —— 靠集数择优会串片。
func TestAssembleSources_selfKeyWinsOverBiggerSibling(t *testing.T) {
	m := &entity.Movie{Mid: 166550, Name: "文武"}
	nameKey := domain.GenerateHashKey("文武")
	siblingKey := domain.GenerateHashKey("文武2026")
	prev := epidLookupFn
	epidLookupFn = func(context.Context, []string) (map[string]map[int]string, error) { return nil, nil }
	t.Cleanup(func() { epidLookupFn = prev })

	mk := func(id int64, key string, n int) entity.MoviePlaySource {
		return entity.MoviePlaySource{
			Id: id, SiteId: "src_lz", PlayFrom: "lzm3u8", MatchKey: key,
			DupCopy: 0, Episodes: epsN(n),
		}
	}
	p := &fakePlay{byMid: []entity.MoviePlaySource{
		mk(4213044, nameKey, 2),    // 文武（本片真身）
		mk(4699733, siblingKey, 8), // 文武2026（被错误关联进来）
	}}
	svc := newFilmService(&fakeSearch{}, &fakeMovie{}, p, &fakeCategory{})
	got, err := svc.assembleSources(context.Background(), m)
	if err != nil {
		t.Fatalf("assembleSources: %v", err)
	}
	if len(got) != 1 || len(got[0].Episodes) != 2 {
		t.Fatalf("应选本片真身的 2 集（选了 8 集就是串片）, got %+v", got)
	}
}
