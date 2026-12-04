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

// GET 路径退化时必须**回落旧节目单**，而不是返回空。
//
// 这是第四轮复核 §3.1 的 P1：退化守卫原本只保证「不覆盖正缓存」，但 GET 路径
// （正缓存过期后的首次回源）在 found=false 时会写负缓存并返回空 —— 旧值留在
// :prev 里没人读，与「保留旧值继续服务」的决策意图相反。
func TestEPG_getPathFallsBackToPrevOnDegrade(t *testing.T) {
	setupLiveCache(t)

	var full int32 = 1
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if atomic.LoadInt32(&full) == 1 {
			_, _ = w.Write([]byte(epgWithChannels(20)))
			return
		}
		_, _ = w.Write([]byte(epgWithChannels(2)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		5: {Id: 5, Name: "源", URL: "http://x/l.m3u", EPGURL: srv.URL + "/epg.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	ctx := context.Background()

	// 首次走 GET：正常写入 20 频道
	resp, err := svc.LiveEPG(ctx, 5, "ch00", "", "")
	if err != nil {
		t.Fatalf("首次 err = %v", err)
	}
	if len(resp.Programs) == 0 {
		t.Fatal("首次应拿到节目单")
	}

	// 模拟正缓存过期（TTL 到了），但 :prev 还在
	key := cache.KeyLiveEPG(5, cache.EpKeyOf(repo.byID[5].EPGURL))
	cache.Del(ctx, key)

	// 上游退化成 2 个频道
	atomic.StoreInt32(&full, 0)

	// GET 必须回落旧节目单，而不是返回空
	resp, err = svc.LiveEPG(ctx, 5, "ch00", "", "")
	if err != nil {
		t.Fatalf("退化时 err = %v", err)
	}
	if len(resp.Programs) == 0 {
		t.Fatal("退化时必须回落旧节目单（当前返回空 = 用户看不到任何节目）")
	}
	if resp.Now == nil && resp.Next == nil {
		t.Fatal("回落旧文档后应仍能算出 now/next（说明回落的是真文档而非空壳）")
	}

	// 回落值应以**短 TTL** 写回正缓存，而不是 26h
	if _, ok := cache.Get[*live.EPG](ctx, key); !ok {
		t.Fatal("回落结果应写入正缓存（否则每次请求都要读一遍 :prev）")
	}
	ttl := cache.TTLOf(ctx, key)
	// 30min 叠 ±10% 抖动 → 27~33min。关键是**远离 26h**。
	if ttl < 27*time.Minute || ttl > 33*time.Minute {
		t.Fatalf("回落值 TTL 应 ≈30min（避免过期数据被当 26h 新鲜数据固化）, got %v", ttl)
	}
}

// 上游直接 500（不是退化，是故障）时也应回落旧节目单 —— 用户视角都是「拉不到」。
func TestEPG_getPathFallsBackToPrevOnFetchError(t *testing.T) {
	setupLiveCache(t)

	var broken int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if atomic.LoadInt32(&broken) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		_, _ = w.Write([]byte(epgWithChannels(10)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		6: {Id: 6, Name: "源", URL: "http://x/l.m3u", EPGURL: srv.URL + "/epg.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	ctx := context.Background()

	if _, err := svc.LiveEPG(ctx, 6, "ch00", "", ""); err != nil {
		t.Fatalf("首次 err = %v", err)
	}
	key := cache.KeyLiveEPG(6, cache.EpKeyOf(repo.byID[6].EPGURL))
	cache.Del(ctx, key)
	atomic.StoreInt32(&broken, 1)

	resp, err := svc.LiveEPG(ctx, 6, "ch00", "", "")
	if err != nil {
		t.Fatalf("故障时 err = %v", err)
	}
	if len(resp.Programs) == 0 {
		t.Fatal("上游故障时应回落旧节目单")
	}
}

// 从来没有成功过（无 :prev）→ 保持原语义：返回空，不报错。
func TestEPG_getPathNoPrevReturnsEmpty(t *testing.T) {
	setupLiveCache(t)

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		7: {Id: 7, Name: "源", URL: "http://x/l.m3u", EPGURL: srv.URL + "/epg.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	resp, err := svc.LiveEPG(context.Background(), 7, "ch00", "", "")
	if err != nil {
		t.Fatalf("无旧值不该报错, got %v", err)
	}
	if len(resp.Programs) != 0 {
		t.Fatalf("无旧值应返回空, got %d", len(resp.Programs))
	}
}
