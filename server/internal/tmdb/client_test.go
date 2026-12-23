package tmdb

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// newTestClient 用 httptest 当 TMDB API 与图片 CDN, 避免任何外网请求。
func newTestClient(t *testing.T, h http.HandlerFunc) *Client {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	return New("aaaabbbbccccddddeeeeffff00001111", "zh-CN", srv.URL, srv.URL+"/img/t/p/")
}

// SearchBackdrop 命中时要带回条目 id 与类型(记录 tmdb_id/tmdb_kind 用)。
func TestSearchBackdrop_ReturnsIDAndKind(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/search/movie":
			_, _ = w.Write([]byte(`{"results":[]}`))
		case "/search/tv":
			_, _ = w.Write([]byte(`{"results":[{"id":111,"name":"某综艺","first_air_date":"2026-01-01","backdrop_path":"/tv.jpg"}]}`))
		default:
			http.NotFound(w, r)
		}
	})
	m, err := c.SearchBackdrop(context.Background(), "某综艺", 2026)
	if err != nil {
		t.Fatalf("SearchBackdrop: %v", err)
	}
	if m.Path != "/tv.jpg" || m.ID != 111 || m.Kind != "tv" {
		t.Fatalf("match=%+v, 期望 path=/tv.jpg id=111 kind=tv", m)
	}
}

// SearchCandidates: movie/tv 都搜; 只收带横图的; 带年份搜不到时做无年份兜底; 拼 w300/w780 图址。
func TestSearchCandidates(t *testing.T) {
	var queries []string
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		queries = append(queries, r.URL.Path+"?"+r.URL.RawQuery)
		switch r.URL.Path {
		case "/search/movie":
			// 带 year 时命中一条带横图 + 一条无横图
			if strings.Contains(r.URL.RawQuery, "year=2024") {
				_, _ = w.Write([]byte(`{"results":[
					{"id":10,"title":"电影A","release_date":"2024-05-01","backdrop_path":"/m1.jpg","poster_path":"/p1.jpg","overview":"简介A"},
					{"id":11,"title":"无图电影","release_date":"2024-06-01","backdrop_path":null}
				]}`))
				return
			}
			_, _ = w.Write([]byte(`{"results":[]}`))
		case "/search/tv":
			// 带年份无结果 → 触发无年份兜底(断言不再带 first_air_date_year)
			if strings.Contains(r.URL.RawQuery, "first_air_date_year") {
				_, _ = w.Write([]byte(`{"results":[]}`))
				return
			}
			_, _ = w.Write([]byte(`{"results":[{"id":20,"name":"综艺B","first_air_date":"2024-03-01","backdrop_path":"/tv1.jpg"}]}`))
		default:
			http.NotFound(w, r)
		}
	})
	out, err := c.SearchCandidates(context.Background(), "片", 2024)
	if err != nil {
		t.Fatalf("SearchCandidates: %v", err)
	}
	if len(out) != 2 {
		t.Fatalf("candidates=%d, 期望 2: %+v", len(out), out)
	}
	mv, tv := out[0], out[1]
	if mv.Kind != "movie" || mv.ID != 10 || mv.Title != "电影A" || mv.Year != 2024 || mv.BackdropPath != "/m1.jpg" || mv.PosterPath != "/p1.jpg" {
		t.Fatalf("movie candidate=%+v", mv)
	}
	if !strings.HasSuffix(mv.Image, "/w780/m1.jpg") || !strings.HasSuffix(mv.Thumb, "/w300/m1.jpg") {
		t.Fatalf("图片地址应按 w780/w300 拼: image=%q thumb=%q", mv.Image, mv.Thumb)
	}
	if tv.Kind != "tv" || tv.ID != 20 || tv.Title != "综艺B" || tv.Year != 2024 {
		t.Fatalf("tv candidate=%+v", tv)
	}
	// tv 那次走了年份 → 无年份兜底
	var sawTvWithYear, sawTvNoYear bool
	for _, q := range queries {
		if strings.HasPrefix(q, "/search/tv?") {
			if strings.Contains(q, "first_air_date_year=2024") {
				sawTvWithYear = true
			} else {
				sawTvNoYear = true
			}
		}
	}
	if !sawTvWithYear || !sawTvNoYear {
		t.Fatalf("tv 应先带年份搜一次再做无年份兜底, queries=%v", queries)
	}
}

// 未配置 key: 三个检索入口都返回可读错误(功能关闭), 不发请求。
func TestSearch_NoKey(t *testing.T) {
	c := New("", "zh-CN", "http://127.0.0.1:1", "")
	if _, err := c.SearchBackdrop(context.Background(), "片", 0); err == nil || !strings.Contains(err.Error(), "not configured") {
		t.Fatalf("SearchBackdrop err=%v", err)
	}
	if _, err := c.SearchCandidates(context.Background(), "片", 0); err == nil || !strings.Contains(err.Error(), "not configured") {
		t.Fatalf("SearchCandidates err=%v", err)
	}
	if _, err := c.BackdropByID(context.Background(), "movie", 1); err == nil || !strings.Contains(err.Error(), "not configured") {
		t.Fatalf("BackdropByID err=%v", err)
	}
}

// BackdropByID: 有横图回路径; 条目无横图回 ""; kind 非法按 movie。
func TestBackdropByID(t *testing.T) {
	var paths []string
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		paths = append(paths, r.URL.Path)
		switch r.URL.Path {
		case "/movie/10":
			_, _ = w.Write([]byte(`{"backdrop_path":"/x.jpg"}`))
		case "/tv/20":
			_, _ = w.Write([]byte(`{"backdrop_path":null}`))
		default:
			http.NotFound(w, r)
		}
	})
	if p, err := c.BackdropByID(context.Background(), "movie", 10); err != nil || p != "/x.jpg" {
		t.Fatalf("movie/10 → %q, %v", p, err)
	}
	if p, err := c.BackdropByID(context.Background(), "tv", 20); err != nil || p != "" {
		t.Fatalf("tv/20 无横图应回空串, got %q, %v", p, err)
	}
	if p, err := c.BackdropByID(context.Background(), "weird", 10); err != nil || p != "/x.jpg" {
		t.Fatalf("kind 非法应按 movie 调: %q, %v", p, err)
	}
	wantLast := "/movie/10"
	if len(paths) == 0 || paths[len(paths)-1] != wantLast {
		t.Fatalf("paths=%v, 期望末次请求 %s", paths, wantLast)
	}
}

// 429 限流不能被当成「无命中」: 否则 MissMark 会被落库成永久「无横图」且不再重查。
func TestSearchBackdrop_RateLimitedIsErrorNotMiss(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusTooManyRequests)
	})
	m, err := c.SearchBackdrop(context.Background(), "现在就出发", 2026)
	if err == nil {
		t.Fatalf("全被 429 挡下应报错, got %+v", m)
	}
	if m.Path == MissMark {
		t.Fatal("429 不该返回 MissMark(落库后永不重查)")
	}
	if !strings.Contains(err.Error(), "429") {
		t.Fatalf("错误应说明限流: %v", err)
	}
}

// 429 只挡下一部分尝试、另一类目有命中 → 仍正常返回命中(不因一次 429 丢掉已有结果)。
func TestSearchBackdrop_RateLimitedOneKindStillFindsTv(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/search/movie") {
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		_, _ = w.Write([]byte(`{"results":[{"id":55,"name":"现在就出发","first_air_date":"2026-09-01","backdrop_path":"/tv.jpg"}]}`))
	})
	m, err := c.SearchBackdrop(context.Background(), "现在就出发", 2026)
	if err != nil {
		t.Fatalf("unexpected err: %v", err)
	}
	if m.Path != "/tv.jpg" || m.ID != 55 || m.Kind != "tv" {
		t.Fatalf("movie 被限流时应拿到 tv 命中, got %+v", m)
	}
}

// 候选列表: 429 → 报错(弹窗提示稍后重试), 而不是回空列表说「没有带横图的候选」。
func TestSearchCandidates_RateLimitedIsError(t *testing.T) {
	c := newTestClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusTooManyRequests)
	})
	if _, err := c.SearchCandidates(context.Background(), "现在就出发", 2026); err == nil {
		t.Fatal("429 应报错")
	}
}
