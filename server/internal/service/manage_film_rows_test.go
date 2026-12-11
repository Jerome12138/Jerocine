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
	return 1, nil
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
		&fakeMovieRows{m: m}, p, nil, nil, nil, nil, nil)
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
func TestDeletePlaySourceRow_refusesChosenRow(t *testing.T) {
	setupCache(t)
	m := &entity.Movie{Mid: 155858, Name: "现在就出发第4季"}
	nameKey := domain.GenerateHashKey(m.Name)
	oldKey := domain.GenerateHashKey("现在就出发第四季")
	p := &fakePlayRows{rows: []entity.MoviePlaySource{
		row(1909192, oldKey, 1, 2, 100),
		row(1995900, nameKey, 0, 92, 200),
	}}
	svc := newManageForRows(m, p)
	if err := svc.DeletePlaySourceRow(context.Background(), m.Mid, 1995900); err == nil {
		t.Fatal("删采纳行必须被拒绝")
	}
	if len(p.deletedIDs) != 0 {
		t.Fatalf("拒绝时不得落库, got %v", p.deletedIDs)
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
