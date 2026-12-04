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

// ---- 未译名发现（Mapped） ----
//
// 没有这个字段，上游新增频道后只能靠人扫列表发现英文名，而「上游新增」与
// 「表漏了」无法区分。后台据此提供「未译名」筛选。

// mixedM3U 含三种频道：已映射（CCTV1）、未映射（上游新增的英文台）、以及将被人工覆盖的一个。
const mixedM3U = "#EXTM3U\n" +
	"#EXTINF:-1 tvg-id=\"CCTV1.cn@SD\" group-title=\"央视\",CCTV1\nhttp://s/c1.m3u8\n" +
	"#EXTINF:-1 tvg-id=\"SomeUnknownChannel.cn@SD\" group-title=\"地方\",Some Unknown Channel (576p)\nhttp://s/u1.m3u8\n"

func TestChannelsManage_mappedFlag(t *testing.T) {
	setupLiveCache(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(mixedM3U))
	}))
	t.Cleanup(srv.Close)

	store := newFakeLiveStateStore()
	// 给未映射那条加人工覆盖 → 它就不再是「未译」
	store.byURL["http://s/u1.m3u8"] = entity.LiveChannelState{
		SourceId: 1, URL: "http://s/u1.m3u8", DisplayName: "某地方台", IsCustom: entity.LiveChannelParsed,
	}
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "iptv-org", URL: srv.URL + "/m.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, store, live.NewClient())

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	byURL := map[string]LiveChannelManageView{}
	for _, v := range resp.Channels {
		byURL[v.URL] = v
	}

	c1 := byURL["http://s/c1.m3u8"]
	if !c1.Mapped || c1.DisplayName != "CCTV-1 综合" {
		t.Fatalf("表命中频道应 mapped=true 且中文名生效, got %+v", c1)
	}
	if c1.TvgID != "CCTV1.cn@SD" {
		t.Fatalf("必须下发原始 tvgId（供运维复制进表）, got %q", c1.TvgID)
	}

	u1 := byURL["http://s/u1.m3u8"]
	if !u1.Mapped || u1.DisplayNameOverride != "某地方台" {
		t.Fatalf("人工覆盖后应 mapped=true（不再算未译）, got %+v", u1)
	}
}

// 表里没有、也没人工覆盖 → mapped=false（直播页会显示英文原名）。
func TestChannelsManage_mappedFalseForUnmapped(t *testing.T) {
	setupLiveCache(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(mixedM3U))
	}))
	t.Cleanup(srv.Close)
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "iptv-org", URL: srv.URL + "/m.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, newFakeLiveStateStore(), live.NewClient())

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	for _, v := range resp.Channels {
		if v.URL != "http://s/u1.m3u8" {
			continue
		}
		if v.Mapped {
			t.Fatalf("无表无覆盖的频道不得 mapped=true, got %+v", v)
		}
		if v.DisplayName != "" {
			t.Fatalf("未映射时 displayName 应为空（前端回落 name 显示英文）, got %q", v.DisplayName)
		}
		if v.TvgID == "" {
			t.Fatal("未映射频道更要下发 tvgId —— 运维靠它补表")
		}
		return
	}
	t.Fatal("未找到未映射频道 u1")
}

// 有意保留英文的频道（境外台）mapped 必须为 true：否则后台「未译名」永远不归零。
//
// 与「未映射」的区别（见 TestChannelsManage_mappedFalseForUnmapped）：
// 前者是我们主动决定不译，后者是待补。两者在 DTO 上的可区分性就是 mapped。
func TestChannelsManage_keepLatinCountedAsMapped(t *testing.T) {
	setupLiveCache(t)
	const m3u = "#EXTM3U\n" +
		// 境外台：表里没有、也不该有中文名 → 有意保留英文
		"#EXTINF:-1 tvg-id=\"ABNChina.us@SD\" group-title=\"Religious\",ABN China (720p)\nhttp://s/abn.m3u8\n" +
		// 对照：真正待补的（表里没有，也不是保留英文）
		"#EXTINF:-1 tvg-id=\"UnknownChannel.cn@SD\" group-title=\"General\",Some Unknown TV (1080p)\nhttp://s/u.m3u8\n"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(m3u))
	}))
	t.Cleanup(srv.Close)
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "iptv-org", URL: srv.URL + "/cn.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	byURL := map[string]LiveChannelManageView{}
	for _, c := range resp.Channels {
		byURL[c.URL] = c
	}
	abn, ok := byURL["http://s/abn.m3u8"]
	if !ok {
		t.Fatal("未找到境外台 abn")
	}
	if !abn.Mapped {
		t.Error("有意保留英文的频道应 mapped=true（不计入未译名）")
	}
	if abn.DisplayName != "" {
		t.Errorf("保留英文时不得产出中文名, got %q", abn.DisplayName)
	}
	unk, ok := byURL["http://s/u.m3u8"]
	if !ok {
		t.Fatal("未找到待补频道 u")
	}
	if unk.Mapped {
		t.Error("真正待补的频道应 mapped=false")
	}
}

// 上游原名本身就是中文 → mapped=true，且**不伪造** displayName。
//
// 真实场景是咪咕内置源（频道名 `CCTV1综合`/`东方卫视`，无 tvg-id、不在表里）。
// 若只按「表命中 / 人工覆盖」判，整整一源的 120 个中文频道会全被列进「未译名」，
// 运维每次打开后台都得重新确认「这批是不是忘了补」—— 发现机制自己造假信号。
func TestChannelsManage_mappedTrueForChineseName(t *testing.T) {
	setupLiveCache(t)
	const m3u = "#EXTM3U\n" +
		// 无 tvg-id、名是中文（模拟咪咕/自建源）
		"#EXTINF:-1 group-title=\"央视\",CCTV1综合\nhttp://s/z1.m3u8\n" +
		// 纯英文兜底：必须仍算未译
		"#EXTINF:-1 group-title=\"地方\",Some English Channel (720p)\nhttp://s/z2.m3u8\n"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(m3u))
	}))
	t.Cleanup(srv.Close)

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "自建源", URL: srv.URL + "/m.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, newFakeLiveStateStore(), live.NewClient())
	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("后台读 err = %v", err)
	}
	byURL := map[string]LiveChannelManageView{}
	for _, v := range resp.Channels {
		byURL[v.URL] = v
	}

	zh := byURL["http://s/z1.m3u8"]
	if !zh.Mapped {
		t.Fatalf("中文原名应 mapped=true（否则中文频道被算成未译）, got %+v", zh)
	}
	if zh.DisplayName != "" {
		t.Fatalf("中文原名不得被回填成 displayName（业务上无「默认译名」）, got %q", zh.DisplayName)
	}
	if zh.Name != "CCTV1综合" {
		t.Fatalf("原名应原样下发, got %q", zh.Name)
	}

	en := byURL["http://s/z2.m3u8"]
	if en.Mapped {
		t.Fatalf("纯英文无映射应 mapped=false（仍待补）, got %+v", en)
	}
}
