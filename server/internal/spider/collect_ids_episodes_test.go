package spider

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// CollectByIds 要回报「影片条数 + 集数合计」—— 后台「重采」提示的集数就靠它
// (此前只回了影片条数, 前端把 1 部当成「入库 1 集」显示, 2026-12-23 用户反馈)。
//
// 出站走 stubTransport(不经网络, 也不触 safehttp 的 loopback 拦截); 落库用空实现 fake。

type stubTransport struct {
	body string
}

func (t *stubTransport) RoundTrip(*http.Request) (*http.Response, error) {
	return &http.Response{
		StatusCode: http.StatusOK,
		Header:     http.Header{"Content-Type": []string{"application/json"}},
		Body:       io.NopCloser(strings.NewReader(t.body)),
	}, nil
}

type fakeTx struct{}

func (fakeTx) WithinTx(ctx context.Context, fn func(ctx context.Context) error) error { return fn(ctx) }

type fakeMovieRepo struct {
	repository.MovieRepository
	got []entity.Movie
}

func (f *fakeMovieRepo) BatchUpsert(_ context.Context, ms []entity.Movie) error {
	f.got = append(f.got, ms...)
	return nil
}

type fakeSearchRepo struct {
	repository.SearchRepository
	wrote int
}

func (f *fakeSearchRepo) BatchUpsert(_ context.Context, rows []entity.MovieSearch) error {
	f.wrote += len(rows)
	return nil
}

type fakePlayRepo struct {
	repository.PlaySourceRepository
	eps []entity.MoviePlaySource
}

func (f *fakePlayRepo) UpsertBatch(_ context.Context, plays []entity.MoviePlaySource) error {
	f.eps = append(f.eps, plays...)
	return nil
}

// 一部片两条线路(3 集 / 1 集) → 集数按最长线路算 3(与 SearchHit.Episodes 同口径), 不是 4。
func TestCollectByIds_ReportsEpisodes(t *testing.T) {
	body := `{"code":1,"list":[{
		"vod_id":155858,"vod_name":"现在就出发第4季","type_id":25,"type_name":"大陆综艺",
		"vod_play_from":"lzm3u8$$$lzm3u8b",
		"vod_play_url":"第1期$http://a/1.m3u8#第2期$http://a/2.m3u8#第3期$http://a/3.m3u8$$$花絮$http://b/1.m3u8"
	}]}`
	movie := &fakeMovieRepo{}
	search := &fakeSearchRepo{}
	play := &fakePlayRepo{}
	e := &Engine{
		fetcher: &Fetcher{client: &http.Client{Transport: &stubTransport{body: body}}},
		movie:   movie, search: search, play: play,
		tx:       fakeTx{},
		category: &fakeCatRepo{},
	}
	src := &entity.CollectSource{Id: "src_lz", Name: "量子", Grade: entity.GradeMaster, Uri: "https://example.com/api.php/provide/vod/"}
	films, episodes, err := e.CollectByIds(context.Background(), src, []int64{155858})
	if err != nil {
		t.Fatalf("CollectByIds: %v", err)
	}
	if films != 1 {
		t.Fatalf("影片条数应为 1, got %d", films)
	}
	if episodes != 3 {
		t.Fatalf("集数应按最长线路计 3(不是两线路相加 4), got %d", episodes)
	}
	if len(movie.got) != 1 || search.wrote != 1 || len(play.eps) == 0 {
		t.Fatalf("落库未发生: movie=%d search=%d play=%d", len(movie.got), search.wrote, len(play.eps))
	}
}
