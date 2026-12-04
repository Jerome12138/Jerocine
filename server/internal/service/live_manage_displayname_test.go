package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/live"
)

// ---- 后台频道名三分：defaultName / displayName / displayNameOverride ----
//
// 事故背景（2026-12-04 审查）：DTO 只有 displayName 一个字段，它既是「生效名」
// 又要承担「人工覆盖」。隐藏开关是整行回传语义，于是每次隐藏都把内置映射表
// 的默认名写成覆盖值 —— 之后改表对该频道不生效，且库里快照只增不减
// （线上 source 1 已积到 90 条）。拆成三字段后：
//
//	defaultName         内置表给的默认名（空 = 无映射）
//	displayName         生效名 = override 非空 ? override : defaultName
//	displayNameOverride 仅人工覆盖（空 = 未覆盖）
//
// 前端整行回传改传 displayNameOverride，改回默认名时传空清除覆盖。

// cnM3U 含一个确定命中内置表的频道（tvg-id 去 @画质 后缀后是 CCTV1.cn）。
const cnM3U = "#EXTM3U\n" +
	"#EXTINF:-1 tvg-id=\"CCTV1.cn@SD\" group-title=\"央视\",CCTV1\nhttp://s/c1.m3u8\n"

func cnLiveService(t *testing.T, state repository.LiveChannelStateRepository) (*LiveService, *int32) {
	t.Helper()
	setupLiveCache(t)
	var hits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		atomic.AddInt32(&hits, 1)
		_, _ = w.Write([]byte(cnM3U))
	}))
	t.Cleanup(srv.Close)
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "iptv-org", URL: srv.URL + "/cn.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, state, live.NewClient())
	return svc, &hits
}

// 无覆盖层：生效名 = 默认名，override 必须为空串（不是 undefined/默认名）。
//
// 这是整条修复的基石：override 一旦回填成默认名，前端整行回传就会固化它。
func TestDisplayName_threeParts_noOverride(t *testing.T) {
	store := newFakeLiveStateStore()
	svc, _ := cnLiveService(t, store)

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	if len(resp.Channels) != 1 {
		t.Fatalf("频道数 = %d, want 1（%+v）", len(resp.Channels), resp.Channels)
	}
	v := resp.Channels[0]
	if v.DefaultName != "CCTV-1 综合" {
		t.Fatalf("defaultName = %q, want CCTV-1 综合（内置表命中）", v.DefaultName)
	}
	if v.DisplayName != v.DefaultName {
		t.Fatalf("未覆盖时 displayName 应等于 defaultName，got %q / %q", v.DisplayName, v.DefaultName)
	}
	if v.DisplayNameOverride != "" {
		t.Fatalf("未覆盖时 displayNameOverride 必须为空串，got %q —— "+
			"回填默认名会让整行回传把它固化进库", v.DisplayNameOverride)
	}
}

// 有人工覆盖：override 与生效名都是覆盖值，defaultName 仍保留内置表值。
func TestDisplayName_threeParts_withOverride(t *testing.T) {
	store := newFakeLiveStateStore()
	svc, _ := cnLiveService(t, store)
	// 预置一条人工改名（与内置表不同）
	store.byURL["http://s/c1.m3u8"] = entity.LiveChannelState{
		SourceId: 1, URL: "http://s/c1.m3u8", DisplayName: "一台", IsCustom: entity.LiveChannelParsed,
	}

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	v := resp.Channels[0]
	if v.DisplayNameOverride != "一台" || v.DisplayName != "一台" {
		t.Fatalf("有覆盖时 override/displayName 都应为「一台」, got %q / %q",
			v.DisplayNameOverride, v.DisplayName)
	}
	if v.DefaultName != "CCTV-1 综合" {
		t.Fatalf("有覆盖时仍须下发 defaultName（改名对话框据此判断「改回默认」）, got %q", v.DefaultName)
	}
}

// 整行回传 override="" => 库中不产生 display_name（不固化）。
//
// 模拟前端「隐藏开关」：hidden 翻转 + displayName 回传 override（未覆盖时为空）。
func TestDisplayName_hideToggleDoesNotPersistDefault(t *testing.T) {
	store := newFakeLiveStateStore()
	svc, _ := cnLiveService(t, store)
	ctx := context.Background()

	before, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	row := before.Channels[0]

	hidden := true
	if err := svc.UpsertChannelState(ctx, LiveChannelInput{
		SourceID: 1, URL: row.URL, Hidden: &hidden,
		DisplayName: row.DisplayNameOverride, // ← 前端按新口径回传 override（空串）
	}); err != nil {
		t.Fatalf("隐藏 err = %v", err)
	}

	got := store.byURL[row.URL]
	if got.DisplayName != "" {
		t.Fatalf("隐藏后库里 display_name = %q, want 空 —— "+
			"回传生效名会把内置表默认名固化，之后改表对该频道失效", got.DisplayName)
	}
	if got.Hidden != entity.LiveChannelHidden {
		t.Fatalf("隐藏状态未落库, hidden = %d", got.Hidden)
	}
	// 生效名仍要显示中文（来自表，不是库）
	after, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("隐藏后后台读 err = %v", err)
	}
	if after.Channels[0].DisplayName != "CCTV-1 综合" {
		t.Fatalf("隐藏后生效名应由内置表兜底, got %q", after.Channels[0].DisplayName)
	}
}

// 改回默认名 => 传空清除覆盖，此后改内置表能立刻生效。
func TestDisplayName_renameBackToDefaultClearsOverride(t *testing.T) {
	store := newFakeLiveStateStore()
	svc, _ := cnLiveService(t, store)
	ctx := context.Background()

	// 先设一个人工覆盖
	if err := svc.UpsertChannelState(ctx, LiveChannelInput{
		SourceID: 1, URL: "http://s/c1.m3u8", DisplayName: "一台",
	}); err != nil {
		t.Fatalf("改 err = %v", err)
	}
	// 再「改回默认名」：前端按 defaultName 相等判定传空
	if err := svc.UpsertChannelState(ctx, LiveChannelInput{
		SourceID: 1, URL: "http://s/c1.m3u8", DisplayName: "",
	}); err != nil {
		t.Fatalf("改回 err = %v", err)
	}

	if got := store.byURL["http://s/c1.m3u8"].DisplayName; got != "" {
		t.Fatalf("改回默认名后库中覆盖应清空, got %q", got)
	}
	resp, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	if resp.Channels[0].DisplayName != "CCTV-1 综合" {
		t.Fatalf("清除覆盖后应回落到内置表, got %q", resp.Channels[0].DisplayName)
	}
}
