package service

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
)

// miguFixture 造一个「健康」的频道树上游：2 个分类 × 8 个频道 = 16 条（过退化阈值）。
func miguFixture(t *testing.T, healthy *int32, degenerate *int32) *httptest.Server {
	t.Helper()
	const rootVoms = "v-root"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		voms := strings.TrimPrefix(r.URL.Path, "/live/v2/tv-data/")
		if degenerate != nil && atomic.LoadInt32(degenerate) == 1 {
			// 实测退化的真实形态：1 分类 1 频道 + 占位 pID
			fmt.Fprint(w, `{"code":200,"body":{"liveList":[{"name":"央视","vomsID":"v-root"}],
				"dataList":[{"name":"CCTV3综艺","pID":"111111"}]}}`)
			return
		}
		if voms == rootVoms {
			fmt.Fprint(w, `{"code":200,"body":{"liveList":[
				{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}],"dataList":[]}}`)
			return
		}
		if healthy != nil {
			atomic.AddInt32(healthy, 1)
		}
		var b strings.Builder
		b.WriteString(`{"code":200,"body":{"dataList":[`)
		for i := 0; i < 8; i++ {
			if i > 0 {
				b.WriteString(",")
			}
			fmt.Fprintf(&b, `{"name":"CH-%s-%d","pID":"6088%02d%02d"}`, voms, i, len(voms), i)
		}
		b.WriteString(`]}}`)
		fmt.Fprint(w, b.String())
	}))
	t.Cleanup(srv.Close)
	return srv
}

func miguSvcFor(t *testing.T, srv *httptest.Server, src *entity.LiveSource) *LiveService {
	t.Helper()
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{src.Id: src}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口
	return svc
}

// 冷启动：拉全量分类 → 归并去重 → migu:// 虚拟地址 + nativeOnly。
func TestMiguChannels_coldFetch(t *testing.T) {
	setupLiveCache(t)
	srv := miguFixture(t, nil, nil)
	src := &entity.LiveSource{Id: 1, Name: "咪咕直播", URL: "v-root", State: entity.LiveSourceEnabled, Kind: entity.LiveSourceKindMigu}
	svc := miguSvcFor(t, srv, src)

	resp, err := svc.LiveChannels(context.Background(), 1)
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if !resp.NativeOnly {
		t.Fatal("咪咕源必须标记 nativeOnly（Web 端据此置灰）")
	}
	if len(resp.Channels) != 16 {
		t.Fatalf("频道数 = %d, want 16", len(resp.Channels))
	}
	if !strings.HasPrefix(resp.Channels[0].URL, "migu://") {
		t.Fatalf("频道地址应为 migu:// 虚拟地址, got %q", resp.Channels[0].URL)
	}
	if !strings.Contains(resp.Channels[0].URL, "f=flv") {
		t.Fatalf("默认应拼 f=flv, got %q", resp.Channels[0].URL)
	}
	// 央视优先
	if resp.Channels[0].Group != "央视" {
		t.Fatalf("首条应归央视, got %q", resp.Channels[0].Group)
	}
}

// 缓存够新 → 不打上游（哪怕上游已经挂了）。
func TestMiguChannels_freshCacheNoUpstream(t *testing.T) {
	setupLiveCache(t)
	var hits int32
	srv := miguFixture(t, &hits, nil)
	src := &entity.LiveSource{Id: 2, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled, Kind: entity.LiveSourceKindMigu}
	svc := miguSvcFor(t, srv, src)
	ctx := context.Background()

	if _, err := svc.LiveChannels(ctx, 2); err != nil {
		t.Fatalf("首次 err = %v", err)
	}
	first := atomic.LoadInt32(&hits)
	if first == 0 {
		t.Fatal("首次应访问上游分类节点")
	}
	if _, err := svc.LiveChannels(ctx, 2); err != nil {
		t.Fatalf("二次 err = %v", err)
	}
	if got := atomic.LoadInt32(&hits); got != first {
		t.Fatalf("缓存仍新鲜时不该再打上游: 首次 %d, 二次 %d", first, got)
	}
}

// 上游退化（1 分类 1 频道）→ 必须保持旧列表，不能让坏响应洗掉可用频道。
func TestMiguChannels_degenerateKeepsOld(t *testing.T) {
	setupLiveCache(t)
	var degenerate int32
	srv := miguFixture(t, nil, &degenerate)
	src := &entity.LiveSource{Id: 3, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled, Kind: entity.LiveSourceKindMigu}
	svc := miguSvcFor(t, srv, src)
	ctx := context.Background()

	resp, err := svc.LiveChannels(ctx, 3)
	if err != nil {
		t.Fatalf("首次 err = %v", err)
	}
	if len(resp.Channels) != 16 {
		t.Fatalf("首次频道数 = %d, want 16", len(resp.Channels))
	}

	// 把缓存标成「过期」（30min 前），再让上游退化
	key := cache.KeyLiveMiguTree("v-root")
	old, ok := cache.Get[live.MiguTree](ctx, key)
	if !ok {
		t.Fatal("应已写缓存")
	}
	old.FetchedAt = time.Now().Add(-time.Hour).UnixMilli()
	if err := cache.Set(ctx, key, miguTreeTTL, old); err != nil {
		t.Fatalf("改缓存 err = %v", err)
	}
	atomic.StoreInt32(&degenerate, 1)

	resp2, err := svc.LiveChannels(ctx, 3)
	if err != nil {
		t.Fatalf("退化后 err = %v", err)
	}
	if len(resp2.Channels) != 16 {
		t.Fatalf("退化响应必须回落旧列表: got %d, want 16", len(resp2.Channels))
	}
}

// 咪咕源必须跳过探源与健康阶梯（否则 migu:// 探不通 → 一上线就被停用）。
func TestProbeChannels_skipsMigu(t *testing.T) {
	setupLiveCache(t)
	srv := miguFixture(t, nil, nil)
	src := &entity.LiveSource{Id: 4, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled, Kind: entity.LiveSourceKindMigu}
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{4: src}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口

	res, err := svc.ProbeChannels(context.Background(), 4, "")
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if len(res) != 0 {
		t.Fatalf("咪咕源不应产生探源结果, got %d", len(res))
	}
	// 失败计数会写进 repo.byID 的 FailStreak —— 咪咕源必须保持 0
	if got := repo.byID[4].FailStreak; got != 0 {
		t.Fatalf("咪咕源不该被记失败, failStreak=%d", got)
	}
}

// 并发回归：冷缓存时多个请求同时进来，**每一个**都必须拿到完整频道列表。
//
// 曾经的实现把结果用闭包外变量旁路传出 —— 抢到执行权的那个拿到树，等锁的全部拿到
// 零值（空列表），且日志一切正常。这条测试就是钉死它。
func TestMiguChannels_concurrentColdStartAllNonEmpty(t *testing.T) {
	setupLiveCache(t)
	var hits int32
	const rootVoms = "v-root"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		voms := strings.TrimPrefix(r.URL.Path, "/live/v2/tv-data/")
		if voms == rootVoms {
			fmt.Fprint(w, `{"code":200,"body":{"liveList":[
				{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}],"dataList":[]}}`)
			return
		}
		atomic.AddInt32(&hits, 1)
		time.Sleep(30 * time.Millisecond) // 制造重叠，否则并发退化成串行
		var b strings.Builder
		b.WriteString(`{"code":200,"body":{"dataList":[`)
		for i := 0; i < 8; i++ {
			if i > 0 {
				b.WriteString(",")
			}
			fmt.Fprintf(&b, `{"name":"CH-%s-%d","pID":"6088%02d%02d"}`, voms, i, len(voms), i)
		}
		b.WriteString(`]}}`)
		fmt.Fprint(w, b.String())
	}))
	defer srv.Close()

	src := &entity.LiveSource{Id: 9, Name: "咪咕", URL: rootVoms,
		State: entity.LiveSourceEnabled, Kind: entity.LiveSourceKindMigu}
	svc := miguSvcFor(t, srv, src)

	const n = 6
	var wg sync.WaitGroup
	results := make([]int, n)
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			resp, err := svc.LiveChannels(context.Background(), 9)
			if err != nil {
				results[idx] = -1
				return
			}
			results[idx] = len(resp.Channels)
		}(i)
	}
	wg.Wait()

	for i, got := range results {
		if got != 16 {
			t.Fatalf("第 %d 个并发请求拿到 %d 条频道（want 16）—— singleflight 结果没共享", i, got)
		}
	}
	// 单飞生效：分类请求数应远小于 n*2（2 个分类 × 6 个并发）
	if got := atomic.LoadInt32(&hits); got >= int32(n*2) {
		t.Fatalf("上游被打 %d 次，单飞没生效（应 < %d）", got, n*2)
	}
}

// 入口腐烂自愈：配置的入口被冻结成「1 分类 1 频道」占位时，必须换候选入口重试。
//
// 2026-12-03 真实故障：老入口 a5f78af9…（原央视节点）被咪咕冻结，只回 1 个分类，
// 于是只拉了那 1 个分类 → 1 个假频道 → 退化守卫拦下 → 端侧看到「咪咕源空表」。
func TestMiguTree_deadEntryFallsBackToNext(t *testing.T) {
	setupLiveCache(t)

	var deadHits, liveHits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		voms := strings.TrimPrefix(r.URL.Path, "/live/v2/tv-data/")
		switch voms {
		case "v-dead":
			atomic.AddInt32(&deadHits, 1)
			// 冻结占位的真实形态：1 个分类 + 1 个占位频道，dataVersion 停在过去
			_, _ = w.Write([]byte(`{"code":200,"dataVersion":"20251110172251","body":{
				"liveList":[{"name":"央视","vomsID":"v-dead"}],
				"dataList":[{"name":"CCTV3综艺","pID":"111111"}]}}`))
		case "v-live":
			atomic.AddInt32(&liveHits, 1)
			_, _ = w.Write([]byte(`{"code":200,"body":{"liveList":[
				{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}]}}`))
		default:
			// 每个分类 12 条（跨分类 pID 相同会被去重，总量要过 MiguMinChannels=10）
			_, _ = w.Write([]byte(miguDataListJSON(12)))
		}
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "咪咕", URL: "v-dead", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-dead", "v-live"}
	svc.SetRefreshPause("migu_refresh", 0)

	chs, err := svc.miguChannels(context.Background(), repo.byID[9])
	if err != nil {
		t.Fatalf("miguChannels err = %v", err)
	}
	if len(chs) == 0 {
		t.Fatal("入口腐烂时应换候选入口拿到频道，而不是空表")
	}
	if atomic.LoadInt32(&deadHits) != 1 || atomic.LoadInt32(&liveHits) != 1 {
		t.Fatalf("应各打一次入口: dead=%d live=%d", deadHits, liveHits)
	}
	// 树里不能混进占位频道
	for _, c := range chs {
		if c.URL != "" && strings.Contains(c.URL, "111111") {
			t.Fatalf("占位频道不得进频道树: %+v", c)
		}
	}
}
