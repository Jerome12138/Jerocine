package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"server/internal/domain/entity"
	"server/internal/live"
)

// 回归：**全部频道被后台隐藏**的 m3u 源不得触发自愈循环。
//
// 这是第三轮复核发现的 P1（直接冲突「禁止持续循环刷新」）：
//   - 旧实现在**覆盖层之后**判空 → 全隐藏的源每次都记异常；
//   - 自愈走 warmOneChannelList（不经覆盖层）总能"成功"；
//   - Done(success=true) 清零冷却 → 每 3 个请求换 1 次完整上游拉取，永久循环。
//
// 修法 A：异常只认「解析层是否拿到有效频道」（found），覆盖层过滤成空不算故障——
// 覆盖层是人工意图，不是上游故障，自愈也解决不了它。
func TestAnomaly_hiddenAllChannelsNoHealLoop(t *testing.T) {
	setupLiveCache(t)

	var m3uHits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		atomic.AddInt32(&m3uHits, 1)
		_, _ = w.Write([]byte(refreshM3U))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		7: {Id: 7, Name: "全隐藏源", URL: srv.URL + "/list.m3u", State: entity.LiveSourceEnabled},
	}}
	// 覆盖层把解析出来的频道全部隐藏
	state := &fakeLiveStateRepo{states: []entity.LiveChannelState{
		{SourceId: 7, URL: "http://s/1.m3u8", Hidden: entity.LiveChannelHidden},
		{SourceId: 7, URL: "http://s/2.m3u8", Hidden: entity.LiveChannelHidden},
	}}
	svc := NewLiveService(repo, state, live.NewClient())

	// 连打 10 次（远超阈值 3）——覆盖层一直是全隐藏
	for i := 0; i < 10; i++ {
		resp, err := svc.LiveChannels(context.Background(), 7)
		if err != nil {
			t.Fatalf("第 %d 次请求 err = %v", i+1, err)
		}
		if len(resp.Channels) != 0 {
			t.Fatalf("全隐藏应返回空列表, got %d", len(resp.Channels))
		}
		time.Sleep(5 * time.Millisecond) // 让后台自愈有机会跑（若被误触发）
	}

	// 关键断言：一次自愈都不该发生
	if svc.anomalies.Cooling(7, live.AnomalyChannels, time.Now().UnixMilli()) {
		t.Fatalf("全隐藏频道不该触发自愈（会进入永久循环）, m3uHits=%d", atomic.LoadInt32(&m3uHits))
	}
	// 上游只该被拉 1 次（首次装载 + 缓存命中），10 次请求不会反复回源
	if got := atomic.LoadInt32(&m3uHits); got > 2 {
		t.Fatalf("全隐藏源不该反复回源, m3uHits=%d（期望 ≤2）", got)
	}
}
