package service

import (
	"context"
	"testing"

	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// ---- 后台「重复源行」：行级明细 + 按行删除 ----
//
// 背景（2026-12-11）：同一 (站点, playFrom) 可能有多行源行（唯一键含 match_key，
// 上游改名/双写副本都留痕），装配只采纳一条。此前后台复用「先到先得」，
// 被丢弃的行完全不可见 —— 排障时看不到真身，也无从判断该删哪条。

type fakeMovieRows struct {
	repository.MovieRepository
	m *entity.Movie
}

func (f *fakeMovieRows) GetByMidIncludingDeleted(_ context.Context, mid int64) (*entity.Movie, error) {
	if f.m == nil || f.m.Mid != mid {
		return nil, domain.ErrMovieNotFound
	}
	return f.m, nil
}

type fakePlayRows struct {
	repository.PlaySourceRepository
	rows        []entity.MoviePlaySource
	matched     []entity.MoviePlaySource
	deletedIDs  []int64
	epidDeleted []int64
}

func (f *fakePlayRows) ListByMid(context.Context, int64) ([]entity.MoviePlaySource, error) {
	return f.rows, nil
}
func (f *fakePlayRows) GetByMatchKeys(context.Context, string, []string) ([]entity.MoviePlaySource, error) {
	return f.matched, nil
}
func (f *fakePlayRows) DeleteEpidByRowIDs(_ context.Context, ids []int64) (int64, error) {
	f.epidDeleted = append(f.epidDeleted, ids...)
	return int64(len(ids)), nil
}
func (f *fakePlayRows) DeleteByID(_ context.Context, id int64) (int64, error) {
	f.deletedIDs = append(f.deletedIDs, id)
	// 真实删除：Tests 会断言「删完后同组剩下的那条接管」，所以假仓储不能只记账。
	// rows 与 matched 都要扫 —— 生产 `DeleteByID` 按主键删，不区分行来自哪个查询；
	// 只扫 rows 会让「附属行（mid NULL，只在 matched 里）」的用例假失败。
	n := int64(0)
	outRows := make([]entity.MoviePlaySource, 0, len(f.rows))
	for _, r := range f.rows {
		if r.Id == id {
			n++
			continue
		}
		outRows = append(outRows, r)
	}
	f.rows = outRows
	outMatched := make([]entity.MoviePlaySource, 0, len(f.matched))
	for _, r := range f.matched {
		if r.Id == id {
			n++
			continue
		}
		outMatched = append(outMatched, r)
	}
	f.matched = outMatched
	return n, nil
}
func (f *fakePlayRows) GetByID(_ context.Context, id int64) (*entity.MoviePlaySource, error) {
	for i := range f.rows {
		if f.rows[i].Id == id {
			return &f.rows[i], nil
		}
	}
	return nil, domain.ErrNotFound
}

type fakeSourcesEmpty struct {
	repository.CollectSourceRepository
}

func (f *fakeSourcesEmpty) List(context.Context, bool) ([]entity.CollectSource, error) {
	return nil, nil
}

func newManageForRows(m *entity.Movie, p *fakePlayRows) *ManageService {
	return NewManageService(&fakeSourcesEmpty{}, nil, nil, nil, nil, nil, nil,
		&fakeMovieRows{m: m}, p, nil, nil, nil, nil, nil, nil)
}

func row(id int64, key string, dup int8, n int, upd int64) entity.MoviePlaySource {
	return entity.MoviePlaySource{
		Id: id, SiteId: "src_lz", PlayFrom: "lzm3u8", MatchKey: key,
		DupCopy: dup, Episodes: epsN(n), UpdatedAt: upd,
	}
}

// 多行时下发 Rows（采纳行在前），单行时不下发。
func TestFilmDetail_rowsOnlyForDuplicateGroups(t *testing.T) {
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季"}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		row(1909192, oldKey, 1, 2, 100),   // 孤儿先到（id 小）
		row(1995900, nameKey, 0, 92, 200), // 真身
		{Id: 3, SiteId: "src_bf", PlayFrom: "bfzym3u8", MatchKey: "x", Episodes: epsN(5)},
	}}
	svc := newManageForRows(m, p)

	d, err := svc.FilmDetail(context.Background(), m.Mid)
	if err != nil {
		t.Fatalf("FilmDetail: %v", err)
	}
	if len(d.Sources) != 2 {
		t.Fatalf("应 2 个源（lz 合并为一条 + bf 一条）, got %d", len(d.Sources))
	}
	lz := d.Sources[0]
	if len(lz.Episodes) != 92 {
		t.Fatalf("采纳行应是 92 集真身（与前台同口径）, got %d", len(lz.Episodes))
	}
	if len(lz.Rows) != 2 {
		t.Fatalf("多行组应下发 2 条明细, got %d", len(lz.Rows))
	}
	if !lz.Rows[0].Chosen || lz.Rows[0].EpisodeCount != 92 {
		t.Fatalf("Rounds[0] 应是采纳行(92 集), got %+v", lz.Rows[0])
	}
	if lz.Rows[1].Chosen || lz.Rows[1].EpisodeCount != 2 {
		t.Fatalf("Rounds[1] 应是冗余行(2 集), got %+v", lz.Rows[1])
	}
	if d.Sources[1].Rows != nil {
		t.Fatal("单行组不应下发 Rows（无重复时不占体积）")
	}
}

// 采纳行的源站 vod id 要下发到源级(后台「重采」弹窗可直接按 id 精确采, 不必再按名搜)。
func TestFilmDetail_sourceVodIdFromChosenRow(t *testing.T) {
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季"}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	rOld := row(1909192, oldKey, 1, 2, 100)
	rOld.SourceVodID = 999
	rNew := row(1995900, nameKey, 0, 92, 200)
	rNew.SourceVodID = 155858
	p := &fakePlayRows{rows: []entity.MoviePlaySource{rOld, rNew}}
	d, err := newManageForRows(m, p).FilmDetail(context.Background(), m.Mid)
	if err != nil {
		t.Fatalf("FilmDetail: %v", err)
	}
	if len(d.Sources) != 1 {
		t.Fatalf("应 1 个源, got %d", len(d.Sources))
	}
	if d.Sources[0].SourceVodId != 155858 {
		t.Fatalf("SourceVodId 应取采纳行的 155858, got %d", d.Sources[0].SourceVodId)
	}
}

// 删冗余行 → 先删派生行再删源行。
func TestDeletePlaySourceRow_deletesRedundantRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季"}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		row(1909192, oldKey, 1, 2, 100),
		row(1995900, nameKey, 0, 92, 200),
	}}
	svc := newManageForRows(m, p)

	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 1909192); err != nil {
		t.Fatalf("删冗余行应成功: %v", err)
	}
	if len(p.epidDeleted) != 1 || p.epidDeleted[0] != 1909192 {
		t.Fatalf("必须先删派生行, got %v", p.epidDeleted)
	}
	if len(p.deletedIDs) != 1 || p.deletedIDs[0] != 1909192 {
		t.Fatalf("应删源行 1909192, got %v", p.deletedIDs)
	}
}

// 采纳行不可删（否则该源失去生效数据）。
// 允许删「当前生效行」：择优只是算法判断，不代表内容正确。
//
// 真实场景：上游同一 vodId 换片（文武 → 文武2026），被选中的是 2026 版，
// 但运营可能认为该保留旧版；此时必须能删掉被选中的那条，剩下的自动接管。
// 唯一仍守的边界是「不能删空组」（见 refusesLastRow）。
func TestDeletePlaySourceRow_allowsChosenRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季"}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		row(1909192, oldKey, 1, 2, 100),
		row(1995900, nameKey, 0, 92, 200),
	}}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 1995900); err != nil {
		t.Fatalf("删采纳行应被允许, got %v", err)
	}
	if len(p.deletedIDs) != 1 || p.deletedIDs[0] != 1995900 {
		t.Fatalf("应删掉 1995900, got %v", p.deletedIDs)
	}
	// 剩下那条接管（组内仍有 1 条，源不会消失）
	if len(p.rows) != 1 || p.rows[0].Id != 1909192 {
		t.Fatalf("剩余行应只剩 1909192, got %+v", p.rows)
	}
}

// 唯一行不可删（会让影片失去该源）。
func TestDeletePlaySourceRow_refusesLastRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 1, Name: "某片"}
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		{Id: 7, SiteId: "src_lz", PlayFrom: "lzm3u8", MatchKey: "k", Episodes: epsN(3)},
	}}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 7); err == nil {
		t.Fatal("删唯一源行必须被拒绝")
	}
}

// 跨片删除（rowId 属于别的 mid）必须被拒绝。
func TestDeletePlaySourceRow_refusesForeignRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 1, Name: "某片"}
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		{Id: 9, SiteId: "src_x", PlayFrom: "x", MatchKey: "k"},
	}}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 999); err == nil {
		t.Fatal("不属于本片的 rowId 必须被拒绝")
	}
}

// 附属站行（mid 为 NULL，靠 match_key 挂片）的重复组也必须能删。
//
// 2026-12-11 审查缺陷：DeletePlaySourceRow 原先只用 `ListByMid` 找目标行，而
// 后台详情页的 sources 是 `ListByMid` **加上** `GetByMatchKeys`（附属行 mid 为 NULL）
// ⇒ 附属行的重复组在后台看得见、点删除却报「源行不属于影片」，看得见删不掉。
func TestDeletePlaySourceRow_deletesAffiliateRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 1, Name: "某片"}
	nameKey := domain.GenerateHashKey(m.Name)
	p := &fakePlayRows{
		rows: nil, // 主站行一条都没有
		matched: []entity.MoviePlaySource{
			row(100, nameKey, 0, 8, 200),
			row(101, nameKey, 0, 6, 100),
		},
	}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 100); err != nil {
		t.Fatalf("删附属站重复行应成功, got %v", err)
	}
	if len(p.deletedIDs) != 1 || p.deletedIDs[0] != 100 {
		t.Fatalf("应删 row 100, got %v", p.deletedIDs)
	}
	if len(p.epidDeleted) != 1 || p.epidDeleted[0] != 100 {
		t.Fatalf("派生行应同步删除, got %v", p.epidDeleted)
	}
}

// 「只有一条附属行」时仍必须拒绝（删掉会让影片彻底失去该源）。
func TestDeletePlaySourceRow_refusesLastAffiliateRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 1, Name: "某片"}
	nameKey := domain.GenerateHashKey(m.Name)
	p := &fakePlayRows{
		matched: []entity.MoviePlaySource{row(100, nameKey, 0, 8, 200)},
	}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 100); err == nil {
		t.Fatal("唯一一条附属行必须拒绝删除")
	}
	if len(p.deletedIDs) != 0 {
		t.Fatalf("拒绝时不得落库, got %v", p.deletedIDs)
	}
}

// 别的影片的行不得借本片的删除入口删掉。
//
// match_key 是片名哈希，同名不同片会共享 ⇒ GetByMatchKeys 会把别的片的行也返回来。
// 若不按 `mid` 过滤，攻击面就是「打开 A 片的详情，删掉 B 片同名的源行」。
func TestDeletePlaySourceRow_refusesOtherMoviesRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 1, Name: "同名片"}
	nameKey := domain.GenerateHashKey(m.Name)
	other := int64(999)
	own := int64(1)
	p := &fakePlayRows{
		// 本片只有一条（不构成重复组）
		rows: []entity.MoviePlaySource{row(10, nameKey, 0, 5, 100)},
		matched: []entity.MoviePlaySource{
			// 本片自己的附属行（mid NULL）
			row(11, nameKey, 0, 5, 100),
			// 同名但属于 mid=999 的另一部片。**必须与另一条同 (site, playFrom) 共存**，
			// 否则会被「不能删空组」先拦掉 —— 那样测不到跨片过滤本身。
			{Id: 12, Mid: &other, SiteId: "src_x", PlayFrom: "x", MatchKey: nameKey, Episodes: make(entity.EpisodeList, 5)},
			{Id: 14, Mid: &other, SiteId: "src_x", PlayFrom: "x", MatchKey: "k2", Episodes: make(entity.EpisodeList, 3)},
			// 本片主站行
			{Id: 13, Mid: &own, SiteId: "src_y", PlayFrom: "y", MatchKey: nameKey, Episodes: make(entity.EpisodeList, 5)},
		},
	}
	svc := newManageForRows(m, p)
	err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 12)
	if err == nil {
		t.Fatal("属于别的影片的源行必须被拒绝")
	}
	for _, id := range p.deletedIDs {
		if id == 12 {
			t.Fatal("不得落库删除 row 12")
		}
	}
}
