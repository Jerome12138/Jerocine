package handler

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/alicebob/miniredis/v2"
	"github.com/gin-gonic/gin"
	"github.com/redis/go-redis/v9"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/live"
	"server/internal/service"
)

// liveHealthReportRepo 只实现 ReportChannelHealth 用到的 Get（其余方法嵌接口置空）。
type liveHealthReportRepo struct {
	repository.LiveSourceRepository
	byID map[int64]*entity.LiveSource
}

func (r *liveHealthReportRepo) Get(_ context.Context, id int64) (*entity.LiveSource, error) {
	s, ok := r.byID[id]
	if !ok {
		return nil, domain.ErrNotFound
	}
	cp := *s
	return &cp, nil
}

// setupLiveHealthReport 起 miniredis + 真 LiveService（repo 用内存 fake），挂上被测 handler。
func setupLiveHealthReport(t *testing.T, srcs map[int64]*entity.LiveSource) (*gin.Engine, *miniredis.Miniredis) {
	t.Helper()
	gin.SetMode(gin.TestMode)
	mr, err := miniredis.Run()
	if err != nil {
		t.Fatalf("miniredis: %v", err)
	}
	rdb := redis.NewClient(&redis.Options{Addr: mr.Addr()})
	cache.Init(rdb, rdb)
	t.Cleanup(func() {
		mr.Close()
		cache.Init(nil, nil) // 还原全局缓存指针，避免污染同包其它用例
	})
	svc := service.NewLiveService(&liveHealthReportRepo{byID: srcs}, nil, live.NewClient())
	h := &Handlers{Live: svc}
	r := gin.New()
	r.POST("/live-sources/:id/health", h.ReportLiveChannelHealth)
	return r, mr
}

func postHealth(r *gin.Engine, id, body string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(http.MethodPost, "/live-sources/"+id+"/health", strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	return w
}

// 上报成功：写 Redis 健康缓存（每频道一条，值含 alive/cors/at），响应 updated=N。
func TestReportLiveChannelHealth_WritesCache(t *testing.T) {
	r, mr := setupLiveHealthReport(t, map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "m3u 源", URL: "http://a.example.com/list.m3u", State: entity.LiveSourceEnabled},
	})
	u1, u2 := "http://a.example.com/1.m3u8", "https://b.example.com/2.m3u8"
	body := `{"results":[{"url":"` + u1 + `","alive":true,"cors":true},{"url":"` + u2 + `","alive":false,"cors":false}]}`
	w := postHealth(r, "1", body)
	if w.Code != http.StatusOK {
		t.Fatalf("应 200, got %d: %s", w.Code, w.Body.String())
	}
	var resp struct {
		Updated int `json:"updated"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &resp); err != nil {
		t.Fatalf("响应应为 JSON: %v, body=%s", err, w.Body.String())
	}
	if resp.Updated != 2 {
		t.Errorf("updated = %d, want 2", resp.Updated)
	}
	// Redis 里两条健康记录都在，且含 alive/cors/at
	srcKey := cache.EpKeyOf("1")
	for _, c := range []struct {
		url   string
		alive bool
		cors  bool
	}{{u1, true, true}, {u2, false, false}} {
		raw, gerr := mr.Get(cache.KeyLiveHealth(srcKey, cache.EpKeyOf(c.url)))
		if gerr != nil {
			t.Fatalf("健康键未写入（%s）: %v", c.url, gerr)
		}
		var rec struct {
			Alive bool  `json:"alive"`
			CORS  bool  `json:"cors"`
			At    int64 `json:"at"`
		}
		if jerr := json.Unmarshal([]byte(raw), &rec); jerr != nil {
			t.Fatalf("健康值应为 JSON: %v, raw=%s", jerr, raw)
		}
		if rec.Alive != c.alive || rec.CORS != c.cors {
			t.Errorf("%s 记录 = {alive:%v cors:%v}, want {alive:%v cors:%v}", c.url, rec.Alive, rec.CORS, c.alive, c.cors)
		}
		if rec.At <= 0 {
			t.Errorf("%s 记录应带探测时刻 at, got %d", c.url, rec.At)
		}
	}
}

// 非 http(s) URL（migu:// 虚拟地址 / 空串）不进健康缓存，也不计入 updated。
func TestReportLiveChannelHealth_SkipsNonHttp(t *testing.T) {
	r, _ := setupLiveHealthReport(t, map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "m3u 源", URL: "http://a.example.com/list.m3u", State: entity.LiveSourceEnabled},
	})
	body := `{"results":[{"url":"migu://608807420?f=flv","alive":false,"cors":false},{"url":"","alive":false,"cors":false},{"url":"http://a.example.com/1.m3u8","alive":true,"cors":true}]}`
	w := postHealth(r, "1", body)
	if w.Code != http.StatusOK {
		t.Fatalf("应 200, got %d: %s", w.Code, w.Body.String())
	}
	var resp struct {
		Updated int `json:"updated"`
	}
	_ = json.Unmarshal(w.Body.Bytes(), &resp)
	if resp.Updated != 1 {
		t.Errorf("updated = %d, want 1（只 http 入缓存）", resp.Updated)
	}
}

// 咪咕源：频道是 migu:// 虚拟地址，端侧探测无意义 → 直接 updated=0，不写缓存。
func TestReportLiveChannelHealth_MiguSourceNoop(t *testing.T) {
	r, _ := setupLiveHealthReport(t, map[int64]*entity.LiveSource{
		4: {Id: 4, Name: "咪咕直播", URL: "", Kind: entity.LiveSourceKindMigu, State: entity.LiveSourceEnabled},
	})
	w := postHealth(r, "4", `{"results":[{"url":"http://a.example.com/1.m3u8","alive":true,"cors":true}]}`)
	if w.Code != http.StatusOK {
		t.Fatalf("应 200, got %d: %s", w.Code, w.Body.String())
	}
	var resp struct {
		Updated int `json:"updated"`
	}
	_ = json.Unmarshal(w.Body.Bytes(), &resp)
	if resp.Updated != 0 {
		t.Errorf("咪咕源 updated = %d, want 0", resp.Updated)
	}
}

// 参数校验：非法 id / 坏 body → 400；未知源 → 404（ErrNotFound → dto.Fail）。
func TestReportLiveChannelHealth_BadRequests(t *testing.T) {
	r, _ := setupLiveHealthReport(t, map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "m3u 源", URL: "http://a.example.com/list.m3u", State: entity.LiveSourceEnabled},
	})
	if w := postHealth(r, "abc", `{"results":[]}`); w.Code != http.StatusBadRequest {
		t.Errorf("非法 id 应 400, got %d", w.Code)
	}
	if w := postHealth(r, "1", `{not json`); w.Code != http.StatusBadRequest {
		t.Errorf("坏 body 应 400, got %d", w.Code)
	}
	if w := postHealth(r, "99", `{"results":[]}`); w.Code != http.StatusNotFound {
		t.Errorf("未知源应 404, got %d: %s", w.Code, w.Body.String())
	}
}
