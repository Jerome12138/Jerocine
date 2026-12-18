package service

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
)

// 端侧探测结果上报（2026-12-17）：写 Redis 健康缓存、覆盖式只留最新。
func TestReportChannelHealth_WritesLatest(t *testing.T) {
	mr := setupLiveCache(t)
	ctx := context.Background()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "普通源", URL: "http://list.example.com/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	const u1 = "http://cdn.example.com/1.m3u8"
	const u2 = "http://cdn.example.com/2.m3u8"

	n, err := svc.ReportChannelHealth(ctx, 1, LiveHealthReportInput{Results: []LiveHealthReportItem{
		{URL: u1, Alive: true, CORS: true},
		{URL: u2, Alive: false, CORS: false},
		{URL: "migu://608807420", Alive: false, CORS: false}, // 虚拟地址：不入缓存
		{URL: "", Alive: false, CORS: false},                 // 空 URL：不入缓存
	}})
	if err != nil {
		t.Fatalf("ReportChannelHealth err = %v", err)
	}
	if n != 2 {
		t.Fatalf("updated = %d, want 2（非 http 与空 URL 应跳过）", n)
	}

	key := cache.KeyLiveHealth(cache.EpKeyOf("1"), cache.EpKeyOf(u1))
	raw, gerr := mr.Get(key)
	if gerr != nil || raw == "" {
		t.Fatalf("健康键 %s 未写入: err=%v", key, gerr)
	}
	var h liveHealthRecord
	if err := json.Unmarshal([]byte(raw), &h); err != nil {
		t.Fatalf("健康值非 JSON: %v, raw=%q", err, raw)
	}
	if !h.Alive || !h.CORS {
		t.Fatalf("健康值不符: %+v", h)
	}
	if h.At <= 0 {
		t.Fatalf("应写入探测时刻 at（ms），got %d", h.At)
	}
	// 非 http 地址不应产生健康键
	if mr.Exists(cache.KeyLiveHealth(cache.EpKeyOf("1"), cache.EpKeyOf("migu://608807420"))) {
		t.Fatal("migu:// 虚拟地址不应写入健康缓存")
	}

	// 再报一次（alive 翻转）→ 覆盖为最新结果，不累积历史
	if _, err := svc.ReportChannelHealth(ctx, 1, LiveHealthReportInput{Results: []LiveHealthReportItem{
		{URL: u1, Alive: false, CORS: false},
	}}); err != nil {
		t.Fatalf("第二次上报 err = %v", err)
	}
	raw2, gerr2 := mr.Get(key)
	if gerr2 != nil {
		t.Fatalf("健康键 %s 读取失败: %v", key, gerr2)
	}
	var h2 liveHealthRecord
	if err := json.Unmarshal([]byte(raw2), &h2); err != nil {
		t.Fatalf("健康值非 JSON: %v", err)
	}
	if h2.Alive || h2.CORS {
		t.Fatalf("应被最新结果覆盖（alive=false）: %+v", h2)
	}
	if len(mr.Keys()) == 0 {
		t.Fatal("至少应有健康键")
	}
	if got := mr.Keys(); len(got) != 2 { // 第一次写的 u1、u2 两个键，覆盖不新增
		t.Fatalf("键数应仍为 2（覆盖写不新增历史），got %v", got)
	}
}

// 咪咕源 / 未知源 / 空结果边界。
func TestReportChannelHealth_Edges(t *testing.T) {
	setupLiveCache(t)
	ctx := context.Background()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "咪咕", Kind: entity.LiveSourceKindMigu, State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	// 咪咕源：跳过，不写缓存、不报错
	n, err := svc.ReportChannelHealth(ctx, 9, LiveHealthReportInput{Results: []LiveHealthReportItem{
		{URL: "http://cdn.example.com/x.m3u8", Alive: false, CORS: false},
	}})
	if err != nil || n != 0 {
		t.Fatalf("咪咕源应跳过: n=%d err=%v", n, err)
	}

	// 未知源：报错（ErrNotFound）
	if _, err := svc.ReportChannelHealth(ctx, 404, LiveHealthReportInput{}); err == nil {
		t.Fatal("未知源应返回错误")
	} else if !strings.Contains(err.Error(), "not found") {
		t.Fatalf("未知源错误应可识别, got %v", err)
	}
}

// attachHealth 应把存储的 at 带回 HealthAt 字段（旧记录无 at → HealthAt 为 nil）。
func TestAttachHealth_SurfacesHealthAt(t *testing.T) {
	mr := setupLiveCache(t)
	ctx := context.Background()

	u1 := "http://cdn.example.com/1.m3u8"
	u2 := "http://cdn.example.com/2.m3u8"
	srcKey := cache.EpKeyOf("1")
	// 新记录：带 at
	if err := mr.Set(cache.KeyLiveHealth(srcKey, cache.EpKeyOf(u1)),
		`{"alive":true,"cors":true,"at":1700000000000}`); err != nil {
		t.Fatalf("miniredis set: %v", err)
	}
	// 旧记录：无 at（兼容读取，不回填）
	if err := mr.Set(cache.KeyLiveHealth(srcKey, cache.EpKeyOf(u2)),
		`{"alive":false,"cors":false}`); err != nil {
		t.Fatalf("miniredis set: %v", err)
	}

	svc := &LiveService{}
	chs := []LiveChannelView{{Name: "A", URL: u1}, {Name: "B", URL: u2}}
	svc.attachHealth(ctx, 1, chs)

	if chs[0].Alive == nil || !*chs[0].Alive || chs[0].CORS == nil || !*chs[0].CORS {
		t.Fatalf("chs[0] 健康标记缺失: %+v", chs[0])
	}
	if chs[0].HealthAt == nil || *chs[0].HealthAt != 1700000000000 {
		t.Fatalf("chs[0].HealthAt = %v, want 1700000000000", chs[0].HealthAt)
	}
	if chs[1].Alive == nil || *chs[1].Alive {
		t.Fatalf("chs[1] alive 应为 false: %+v", chs[1])
	}
	if chs[1].HealthAt != nil {
		t.Fatalf("旧记录无 at ⇒ HealthAt 应为 nil, got %v", *chs[1].HealthAt)
	}
}
