package service

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/tmdb"
)

// ---- 后台手动回填横图（候选列表 / 按选定条目回填）----

var errBackdropTestNotFound = errors.New("not found")

type fakeBackdropMovieRepo struct {
	repository.MovieRepository
	m         *entity.Movie
	backdrop  string
	tmdbID    int64
	tmdbKind  string
	missMarks int
}

func (f *fakeBackdropMovieRepo) GetByMid(_ context.Context, mid int64) (*entity.Movie, error) {
	if f.m != nil && f.m.Mid == mid {
		return f.m, nil
	}
	return nil, errBackdropTestNotFound
}

func (f *fakeBackdropMovieRepo) UpdateBackdrop(_ context.Context, _ int64, url string) (bool, error) {
	f.backdrop = url
	if url == tmdb.MissMark {
		f.missMarks++
	}
	return true, nil
}

func (f *fakeBackdropMovieRepo) UpdateTmdb(_ context.Context, _ int64, id int64, kind string) error {
	f.tmdbID, f.tmdbKind = id, kind
	return nil
}

type fakeBackdropSearchRepo struct {
	repository.SearchRepository
	backdrop string
}

func (f *fakeBackdropSearchRepo) UpdateBackdrop(_ context.Context, _ int64, url string) error {
	f.backdrop = url
	return nil
}

type fakeBackdropSiteCfg struct {
	repository.SiteConfigRepository
	key string
}

func (f *fakeBackdropSiteCfg) Get(context.Context) (*entity.SiteConfig, error) {
	return &entity.SiteConfig{TmdbAPIKey: f.key}, nil
}

func newBackdropSvc(t *testing.T, h http.HandlerFunc) (*BackdropService, *fakeBackdropMovieRepo, *fakeBackdropSearchRepo) {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	mr := &fakeBackdropMovieRepo{m: &entity.Movie{Mid: 7, Name: "现在就出发第4季", Year: 2026}}
	sr := &fakeBackdropSearchRepo{}
	svc := &BackdropService{
		movie:   mr,
		search:  sr,
		blob:    &capturingBlob{},
		client:  tmdb.New("aaaabbbbccccddddeeeeffff00001111", "zh-CN", srv.URL, srv.URL+"/img/t/p/"),
		siteCfg: &fakeBackdropSiteCfg{key: "aaaabbbbccccddddeeeeffff00001111"},
	}
	return svc, mr, sr
}

// Candidates: keyword 空用影片名+年份去 TMDB 搜, 回候选条目。
func TestBackdropCandidates_DefaultsToMovieName(t *testing.T) {
	var qs []string
	svc, _, _ := newBackdropSvc(t, func(w http.ResponseWriter, r *http.Request) {
		qs = append(qs, r.URL.RawQuery)
		switch r.URL.Path {
		case "/search/movie":
			if strings.Contains(r.URL.RawQuery, "year=2026") {
				_, _ = w.Write([]byte(`{"results":[{"id":10,"title":"现在就出发","release_date":"2026-01-01","backdrop_path":"/a.jpg"}]}`))
				return
			}
			_, _ = w.Write([]byte(`{"results":[]}`))
		case "/search/tv":
			_, _ = w.Write([]byte(`{"results":[]}`))
		default:
			http.NotFound(w, r)
		}
	})
	cands, err := svc.Candidates(context.Background(), 7, "", 0)
	if err != nil {
		t.Fatalf("Candidates: %v", err)
	}
	if len(cands) != 1 || cands[0].ID != 10 || cands[0].Kind != "movie" || cands[0].Title != "现在就出发" {
		t.Fatalf("candidates=%+v", cands)
	}
	if len(qs) == 0 || !strings.Contains(qs[0], "year=2026") {
		t.Fatalf("year 应回退影片年份, queries=%v", qs)
	}
}

// Candidates: 显式 keyword/year 覆盖影片名/年份(弹窗改词重搜)。
func TestBackdropCandidates_ExplicitKeywordOverrides(t *testing.T) {
	var queries []string
	svc, _, _ := newBackdropSvc(t, func(w http.ResponseWriter, r *http.Request) {
		queries = append(queries, r.URL.RawQuery)
		if r.URL.Path == "/search/movie" && strings.Contains(r.URL.RawQuery, "query=%E6%96%B0%E8%AF%8D") {
			_, _ = w.Write([]byte(`{"results":[]}`))
			return
		}
		_, _ = w.Write([]byte(`{"results":[]}`))
	})
	if _, err := svc.Candidates(context.Background(), 7, "新词", 1999); err != nil {
		t.Fatalf("Candidates: %v", err)
	}
	if len(queries) == 0 || !strings.Contains(queries[0], "query=%E6%96%B0%E8%AF%8D") || !strings.Contains(queries[0], "year=1999") {
		t.Fatalf("显式 keyword/year 应生效, queries=%v", queries)
	}
}

// FillByID: 按选定条目 id 取横图 → 下载 → 双表回填 + 记录 tmdb 身份。
func TestBackdropFillByID_Filled(t *testing.T) {
	raw := readFixture(t, "backdrop_sample.jpg")
	svc, mr, sr := newBackdropSvc(t, func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/movie/10":
			_, _ = w.Write([]byte(`{"backdrop_path":"/a.jpg"}`))
			return
		case "/img/t/p/w1280/a.jpg":
			_, _ = w.Write(raw)
			return
		}
		http.NotFound(w, r)
	})
	status, err := svc.FillByID(context.Background(), 7, 10, "movie")
	if err != nil || status != "filled" {
		t.Fatalf("FillByID status=%q err=%v, 期望 filled", status, err)
	}
	if mr.tmdbID != 10 || mr.tmdbKind != "movie" {
		t.Fatalf("tmdb 身份未记录: id=%d kind=%q", mr.tmdbID, mr.tmdbKind)
	}
	if !strings.Contains(mr.backdrop, "backdrop/7") || sr.backdrop != mr.backdrop {
		t.Fatalf("双表回填不一致: movie=%q search=%q", mr.backdrop, sr.backdrop)
	}
}

// FillOneQuery: 改词重查遇网络/上游失败 → 报错(不谎报 miss, 也不写哨兵)。
func TestBackdropFillOneQuery_NetworkErrorReportsError(t *testing.T) {
	svc, mr, _ := newBackdropSvc(t, func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	})
	status, err := svc.FillOneQuery(context.Background(), 7, "现在就出发第四季", 2026)
	if err == nil {
		t.Fatalf("上游 500 应报错, got status=%q err=nil", status)
	}
	if mr.missMarks != 0 {
		t.Fatalf("网络失败不该写 miss 哨兵, got %d", mr.missMarks)
	}
	if strings.Contains(err.Error(), "没有横图") {
		t.Fatalf("错误文案不该说「没横图」: %v", err)
	}
}

// FillByID: 选定条目没有横图 → 判 miss(写哨兵), 不下载。
func TestBackdropFillByID_MissingBackdropMarksMiss(t *testing.T) {
	svc, mr, _ := newBackdropSvc(t, func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/tv/20":
			_, _ = w.Write([]byte(`{"backdrop_path":null}`))
			return
		}
		http.NotFound(w, r)
	})
	status, err := svc.FillByID(context.Background(), 7, 20, "tv")
	if err != nil || status != "miss" {
		t.Fatalf("FillByID status=%q err=%v, 期望 miss", status, err)
	}
	if mr.missMarks != 1 {
		t.Fatalf("原无横图应写 miss 哨兵一次, got %d", mr.missMarks)
	}
	if mr.tmdbID != 20 || mr.tmdbKind != "tv" {
		t.Fatalf("tmdb 身份应记录下来(即便无横图): id=%d kind=%q", mr.tmdbID, mr.tmdbKind)
	}
}
