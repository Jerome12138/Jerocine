package service

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
)

// epgWithChannels 生成含 n 个频道的 XMLTV。
func epgWithChannels(n int) string {
	var b strings.Builder
	b.WriteString(`<?xml version="1.0" encoding="UTF-8"?>` + "\n<tv>\n")
	base := time.Now().UTC().Truncate(time.Hour)
	// 节目窗口必须**覆盖全天**：早前每个频道只有一条 1 小时的节目，若测试在该小时之外
	// 才跑（如 21:31 跑 20:30~21:30 的夹具），ProgrammesFrom 会认为全部已播完而返回空 ——
	// 表现为「同一份用例时过时不过」的 flake。改成一条覆盖 24h 的节目，任何时刻都有当前档；
	// 频道数仍是 n（退化守卫只看这个）。
	start := base.Add(-2 * time.Hour)
	stop := start.Add(24 * time.Hour)
	f := func(t time.Time) string {
		return t.In(time.FixedZone("CST", 8*3600)).Format("20060102150405") + " +0800"
	}
	for i := 0; i < n; i++ {
		id := fmt.Sprintf("ch%02d", i)
		fmt.Fprintf(&b, "  <channel id=%q><display-name>频道%02d</display-name></channel>\n", id, i)
		fmt.Fprintf(&b, "  <programme start=%q stop=%q channel=%q><title>节目%02d</title></programme>\n",
			f(start), f(stop), id, i)
	}
	b.WriteString("</tv>\n")
	return b.String()
}

// 退化守卫（A 方案）：新解析出的频道数不足上一版一半 → 保留旧值。
//
// 没有它的话，上游偶发一次残缺响应就会被缓存 26h，节目单空掉一整天。
func TestEPG_degradeGuardKeepsOld(t *testing.T) {
	setupLiveCache(t)

	var full int32 = 1 // 1 = 返回完整版
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if atomic.LoadInt32(&full) == 1 {
			_, _ = w.Write([]byte(epgWithChannels(20)))
			return
		}
		_, _ = w.Write([]byte(epgWithChannels(2)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		3: {Id: 3, Name: "有节目单", URL: "http://x/l.m3u", EPGURL: srv.URL + "/epg.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	ctx := context.Background()

	// 第一次：完整版，正常写入
	if !svc.refreshEPGOne(ctx, repo.byID[3]) {
		t.Fatal("首次刷新应成功")
	}
	key := cache.KeyLiveEPG(3, cache.EpKeyOf(repo.byID[3].EPGURL))
	doc, ok := cache.Get[live.EPG](ctx, key)
	if !ok || len(doc.ByChannel) != 20 {
		t.Fatalf("首版应 20 频道, got ok=%v n=%d", ok, len(doc.ByChannel))
	}

	// 第二次：上游只剩 2 个频道（明显缩水）→ 必须拒绝
	atomic.StoreInt32(&full, 0)
	if svc.refreshEPGOne(ctx, repo.byID[3]) {
		t.Fatal("退化响应应判失败")
	}
	doc, ok = cache.Get[live.EPG](ctx, key)
	if !ok || len(doc.ByChannel) != 20 {
		t.Fatalf("退化后应保留旧值 20 频道, got ok=%v n=%d", ok, len(doc.ByChannel))
	}
	// 基准也不能被污染，否则第二天没得比
	prev, ok := cache.Get[live.EPG](ctx, key+":prev")
	if !ok || len(prev.ByChannel) != 20 {
		t.Fatalf("基准应保持 20 频道, got ok=%v n=%d", ok, len(prev.ByChannel))
	}
}

// 边界：新值恰为旧值一半 → **不算**退化（只有严格小于一半才拒绝）。
func TestEPGDegraded_threshold(t *testing.T) {
	cases := []struct {
		prev, next int
		want       bool
	}{
		{0, 5, false},   // 无基准
		{5, 0, false},   // 新值为空交给失败路径
		{20, 10, false}, // 恰好一半：接受
		{20, 9, true},   // 不足一半：拒绝
		{2, 1, false},   // 小源同样按比例，不误伤
		{700, 2, true},  // 大源缩成 2：拒绝
	}
	for _, c := range cases {
		if got := epgDegraded(c.prev, c.next); got != c.want {
			t.Fatalf("epgDegraded(%d,%d) = %v, want %v", c.prev, c.next, got, c.want)
		}
	}
}

// 没有上一版时（首次拉取）必须放行 —— 否则新源永远进不来。
func TestEPG_degradeGuardNoBaselineAllows(t *testing.T) {
	setupLiveCache(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(epgWithChannels(3)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		4: {Id: 4, Name: "新源", URL: "http://x/l.m3u", EPGURL: srv.URL + "/e.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	if !svc.refreshEPGOne(context.Background(), repo.byID[4]) {
		t.Fatal("首次拉取（无基准）应放行，即使只有 3 个频道")
	}
}
