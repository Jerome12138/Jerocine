package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
)

// waitUntil 轮询等待条件成立（后台自愈是 goroutine，不能用固定 sleep 赌时序）。
func waitUntil(t *testing.T, d time.Duration, cond func() bool) bool {
	t.Helper()
	deadline := time.Now().Add(d)
	for time.Now().Before(deadline) {
		if cond() {
			return true
		}
		time.Sleep(10 * time.Millisecond)
	}
	return cond()
}

// 短时多次失败 → 触发一次自愈；自愈成功时把缓存修好。
//
// 上游时序：前 3 次 500（用户请求），第 4 次起 200（正好是自愈那次）。
func TestAnomaly_selfHealsChannels(t *testing.T) {
	setupLiveCache(t)

	// 只有第 1 次上游请求失败；后续（含自愈那次）成功。
	// 注意：失败会写 5 分钟负缓存，所以用户第 2/3 次请求**不会再打上游**，
	// 但每次都会拿到空列表 —— 异常计数照常累积，这正是我们要的语义。
	var hits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if atomic.AddInt32(&hits, 1) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		_, _ = w.Write([]byte(refreshM3U))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "抖动源", URL: srv.URL + "/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	// 阈值 3 / 窗口 2min / 冷却 5min 用默认值即可

	ctx := context.Background()
	for i := 0; i < 3; i++ {
		resp, err := svc.LiveChannels(ctx, 1)
		if err != nil {
			t.Fatalf("第 %d 次请求 err = %v", i+1, err)
		}
		if len(resp.Channels) != 0 {
			t.Fatalf("第 %d 次应拿到空列表", i+1)
		}
	}

	// 自愈会再打一次上游（第 2 次），成功后应把频道写进缓存
	key := cache.KeyLiveChannels(1, cache.EpKeyOf(srv.URL+"/a.m3u"))
	if !waitUntil(t, 3*time.Second, func() bool {
		v, ok := cache.Get[LiveChannelsResp](ctx, key)
		return ok && len(v.Channels) > 0
	}) {
		t.Fatalf("自愈成功后缓存应被修复（上游请求数 %d）", atomic.LoadInt32(&hits))
	}
	if got := atomic.LoadInt32(&hits); got < 2 {
		t.Fatalf("自愈应至少再打一次上游, hits=%d", got)
	}
}

// 自愈失败（上游仍坏）→ 进入冷却，之后的异常不再反复刷新。
func TestAnomaly_cooldownStopsLoop(t *testing.T) {
	setupLiveCache(t)

	var hits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		atomic.AddInt32(&hits, 1)
		w.WriteHeader(http.StatusInternalServerError) // 一直坏
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "坏源", URL: srv.URL + "/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	ctx := context.Background()

	// 前 3 次凑满阈值 → 触发自愈（第 4 次上游请求）
	for i := 0; i < 3; i++ {
		_, _ = svc.LiveChannels(ctx, 1)
	}
	// 自愈失败后进入冷却（用 Cooling 判断，别用请求次数：负缓存会挡住后续请求）
	if !waitUntil(t, 3*time.Second, func() bool {
		return svc.anomalies.Cooling(1, live.AnomalyChannels, time.Now().UnixMilli())
	}) {
		t.Fatalf("自愈失败后应处于冷却期, hits=%d", atomic.LoadInt32(&hits))
	}

	// 等自愈真正跑完（它会再打一次上游），再取基线 —— 否则会把在途请求误算成「又刷了」
	if !waitUntil(t, 3*time.Second, func() bool { return atomic.LoadInt32(&hits) >= 2 }) {
		t.Fatalf("自愈应至少打一次上游, hits=%d", atomic.LoadInt32(&hits))
	}
	time.Sleep(50 * time.Millisecond) // 让 Done 落定

	after := atomic.LoadInt32(&hits)
	// 冷却期内继续上报大量异常：不得再起自愈
	for i := 0; i < 20; i++ {
		svc.noteAnomaly(1, live.AnomalyChannels)
	}
	time.Sleep(100 * time.Millisecond)
	if got := atomic.LoadInt32(&hits); got != after {
		t.Fatalf("冷却期内不得再触发刷新: before=%d after=%d", after, got)
	}
}

// 咪咕频道树失败同样会触发自愈（走另一个数据面，互不影响）。
func TestAnomaly_selfHealsMiguTree(t *testing.T) {
	setupLiveCache(t)

	var treeHits int32
	var degenerate int32 = 1 // 先坏
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/live/v2/tv-data/v-root" {
			_, _ = w.Write([]byte(`{"code":200,"body":{"liveList":[{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}]}}`))
			return
		}
		atomic.AddInt32(&treeHits, 1)
		if atomic.LoadInt32(&degenerate) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		_, _ = w.Write([]byte(miguDataListJSON(16)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口
	ctx := context.Background()

	for i := 0; i < 3; i++ {
		_, _ = svc.LiveChannels(ctx, 9)
	}
	if !waitUntil(t, 3*time.Second, func() bool {
		return svc.anomalies.Cooling(9, live.AnomalyMiguTree, time.Now().UnixMilli())
	}) {
		t.Fatalf("咪咕树失败应触发自愈并进入冷却, treeHits=%d", atomic.LoadInt32(&treeHits))
	}

	// 恢复上游 → 冷却结束后应能把树修好
	atomic.StoreInt32(&degenerate, 0)
	key := cache.KeyLiveMiguTree("v-root")
	// 手动跑一次自愈（等价于冷却结束后的下一次触发），避免测试里等 5 分钟
	svc.anomalies.Done(9, live.AnomalyMiguTree, false, time.Now().UnixMilli()-6*60*1000)
	svc.selfHeal(9, live.AnomalyMiguTree)
	if v, ok := cache.Get[live.MiguTree](ctx, key); !ok || len(v.Channels) == 0 {
		t.Fatalf("恢复后自愈应把频道树写好: ok=%v n=%d", ok, len(v.Channels))
	}
}

// 咪咕频道树失败后写 60s 负缓存：期间请求不再各跑一遍「根 + 8 分类」，
// 但**异常仍要上报**（否则计数到不了阈值，自愈永远不触发，监控变成摆设）。
//
// 这是「加负缓存」最容易踩的坑，单独钉住。
func TestMigu_failNegativeCache(t *testing.T) {
	setupLiveCache(t)

	var treeHits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/live/v2/tv-data/v-root2" {
			_, _ = w.Write([]byte(`{"code":200,"body":{"liveList":[{"name":"央视","vomsID":"v-cctv2"}]}}`))
			return
		}
		atomic.AddInt32(&treeHits, 1)
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		11: {Id: 11, Name: "咪咕", URL: "v-root2", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口
	ctx := context.Background()

	// 第一次：真回源（根 + 1 分类 = 2 次）
	for i := 0; i < 2; i++ {
		_, _ = svc.LiveChannels(ctx, 11)
		if i == 0 {
			// treeHits 只统计**分类**请求（根请求走上面的 liveList 分支不计数）
			if got := atomic.LoadInt32(&treeHits); got != 1 {
				t.Fatalf("首次应回源 1 次分类, got %d", got)
			}
		}
	}
	// 负缓存已写入
	if _, ok := cache.Get[int64](ctx, cache.KeyLiveMiguFail("v-root2")); !ok {
		t.Fatal("失败后应写 60s 负缓存标记")
	}

	before := atomic.LoadInt32(&treeHits)

	// 负缓存期内**异常仍要累加**（第四轮 §3.6 的不变式）：
	// 前两次请求已经记了 2 次异常，再来一次就够阈值 3 → 触发一次自愈。
	// 若谁把 noteAnomaly 挪到负缓存短路之后，这里会等不到自愈而超时。
	for i := 0; i < 3 && atomic.LoadInt32(&treeHits) == before; i++ {
		_, _ = svc.LiveChannels(ctx, 11)
	}
	if !waitUntil(t, 2*time.Second, func() bool {
		return atomic.LoadInt32(&treeHits) > before
	}) {
		t.Fatal("负缓存期内仍应上报异常，并在攒够阈值后触发一次自愈回源（当前一次都没有 = 异常计数被短路了）")
	}

	// 自愈只允许回源**一次**：它绕过负缓存（这是有意的，自愈就是要重新拉），
	// 但不能变成每次请求都回源 —— 负缓存把压力从 O(请求数) 压到 O(冷却周期)。
	after := atomic.LoadInt32(&treeHits)
	if after-before != 1 {
		t.Fatalf("自愈应恰好回源 1 次, got %d", after-before)
	}

	// 自愈之后（仍在负缓存期 + 冷却内）：请求路径不得再回源
	for i := 0; i < 5; i++ {
		_, _ = svc.LiveChannels(ctx, 11)
	}
	if got := atomic.LoadInt32(&treeHits); got != after {
		t.Fatalf("自愈之后请求路径不得再回源: before=%d after=%d", after, got)
	}
}
