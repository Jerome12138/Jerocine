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

	"github.com/alicebob/miniredis/v2"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
	"server/internal/taskcenter"
)

// ---- 通用夹具 ----

const refreshM3U = "#EXTM3U\n" +
	"#EXTINF:-1 tvg-id=\"c1\" group-title=\"央视\",CCTV-1 综合\nhttp://s/1.m3u8\n" +
	"#EXTINF:-1 group-title=\"卫视\",湖南卫视\nhttp://s/2.m3u8\n"

// miguDataListJSON 造 n 个真实形状的频道（pID 用递增数字，避免命中占位号退化守卫）。
func miguDataListJSON(n int) string {
	var b strings.Builder
	b.WriteString(`{"code":200,"body":{"dataList":[`)
	for i := 0; i < n; i++ {
		if i > 0 {
			b.WriteString(",")
		}
		b.WriteString(`{"name":"CH`)
		b.WriteString(fmt.Sprintf("%02d", i))
		b.WriteString(`","pID":"6088123`)
		b.WriteString(fmt.Sprintf("%02d", i))
		b.WriteString(`"}`)
	}
	b.WriteString(`]}}`)
	return b.String()
}

// liveUpstream 一个同时提供 m3u 与咪咕频道树的上游，返回请求计数指针。
func liveUpstream(t *testing.T) (srv *httptest.Server, m3uHits, treeHits *int32) {
	t.Helper()
	var m3u, tree int32
	srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case strings.HasSuffix(r.URL.Path, ".m3u"):
			atomic.AddInt32(&m3u, 1)
			_, _ = w.Write([]byte(refreshM3U))
		case strings.Contains(r.URL.Path, "/live/v2/tv-data/"):
			atomic.AddInt32(&tree, 1)
			if r.URL.Path == "/live/v2/tv-data/v-root" {
				// 根节点给 2 个分类：健康形态是 12 个，1 个会被「入口退化」判掉
				_, _ = w.Write([]byte(`{"code":200,"body":{"liveList":[{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}]}}`))
				return
			}
			_, _ = w.Write([]byte(miguDataListJSON(16)))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	return srv, &m3u, &tree
}

// cacheKeysOf 列某源前缀下的缓存键（miniredis 全量取后按前缀过滤）。
func cacheKeysOf(mr *miniredis.Miniredis, id int64) []string {
	prefix := fmt.Sprintf("v1:live:ch:%d:", id)
	var ks []string
	for _, k := range mr.Keys() {
		if strings.HasPrefix(k, prefix) {
			ks = append(ks, k)
		}
	}
	return ks
}

// ---- RefreshChannelListsAll ----

// 只预热「启用 + m3u + 未阶梯停用」的源；咪咕源与停用源一律不碰上上游。
func TestRefreshChannelListsAll_scope(t *testing.T) {
	setupLiveCache(t)
	srv, m3uHits, _ := liveUpstream(t)
	now := time.Now().UnixMilli()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "正常源", URL: srv.URL + "/a.m3u", State: entity.LiveSourceEnabled},
		2: {Id: 2, Name: "停用源", URL: srv.URL + "/b.m3u", State: entity.LiveSourceDisabled},
		3: {Id: 3, Name: "停用期内", URL: srv.URL + "/c.m3u", State: entity.LiveSourceEnabled,
			DisabledUntil: now + 3600_000},
		4: {Id: 4, Name: "咪咕源", URL: "v-root", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.SetRefreshPause("live_channels_refresh", 0)

	res, err := svc.RefreshChannelListsAll(context.Background())
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if res.Total != 1 || res.OK != 1 {
		t.Fatalf("Total/OK = %d/%d, want 1/1（只有正常源参与）", res.Total, res.OK)
	}
	if res.Skipped != 1 {
		t.Fatalf("Skipped = %d, want 1（阶梯停用期内跳过）", res.Skipped)
	}
	if got := atomic.LoadInt32(m3uHits); got != 1 {
		t.Fatalf("上游 m3u 请求 %d 次, want 1", got)
	}
}

// 上游变坏时**不得**清掉已有缓存（否则用户从「有频道」直接掉到「无频道」）。
func TestRefreshChannelListsAll_failureKeepsCache(t *testing.T) {
	mr := setupLiveCache(t)
	var fail int32
	flaky := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if atomic.LoadInt32(&fail) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		_, _ = w.Write([]byte(refreshM3U))
	}))
	defer flaky.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源", URL: flaky.URL + "/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.SetRefreshPause("live_channels_refresh", 0)

	if res, err := svc.RefreshChannelListsAll(context.Background()); err != nil || res.OK != 1 {
		t.Fatalf("首次预热应成功: %+v %v", res, err)
	}
	before := cacheKeysOf(mr, 1)
	if len(before) == 0 {
		t.Fatal("首次预热后应有频道缓存")
	}

	// 记录缓存里的频道数（只比键数量不够：用空列表覆盖同样是「键还在、内容没了」）
	key := cache.KeyLiveChannels(1, cache.EpKeyOf(flaky.URL+"/a.m3u"))
	cachedBefore, okBefore := cache.Get[LiveChannelsResp](context.Background(), key)
	if !okBefore || len(cachedBefore.Channels) == 0 {
		t.Fatal("首次预热后缓存应有频道内容")
	}

	atomic.StoreInt32(&fail, 1)
	res, err := svc.RefreshChannelListsAll(context.Background())
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if res.Failed != 1 {
		t.Fatalf("Failed = %d, want 1", res.Failed)
	}
	if after := cacheKeysOf(mr, 1); len(after) != len(before) {
		t.Fatalf("失败不得动缓存: before=%v after=%v", before, after)
	}
	cachedAfter, okAfter := cache.Get[LiveChannelsResp](context.Background(), key)
	if !okAfter || len(cachedAfter.Channels) != len(cachedBefore.Channels) {
		t.Fatalf("失败不得覆盖缓存内容: before=%d after=%d",
			len(cachedBefore.Channels), len(cachedAfter.Channels))
	}
}

// ---- RefreshMiguTreeAll ----

// 预热把频道树写进缓存，之后取频道直接命中（不再打上游）。
func TestRefreshMiguTreeAll_warmsCache(t *testing.T) {
	setupLiveCache(t)
	srv, _, treeHits := liveUpstream(t)

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口
	svc.SetRefreshPause("migu_refresh", 0)

	res, err := svc.RefreshMiguTreeAll(context.Background())
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if res.Total != 1 || res.OK != 1 {
		t.Fatalf("Total/OK = %d/%d, want 1/1", res.Total, res.OK)
	}
	firstHits := atomic.LoadInt32(treeHits)
	if firstHits < 2 { // 根 + 至少 1 个分类
		t.Fatalf("上游应至少被请求 2 次（根+分类），实际 %d", firstHits)
	}

	chs, err := svc.miguChannels(context.Background(), repo.byID[9])
	if err != nil {
		t.Fatalf("miguChannels err = %v", err)
	}
	if len(chs) == 0 {
		t.Fatal("预热后应有频道")
	}
	if got := atomic.LoadInt32(treeHits); got != firstHits {
		t.Fatalf("命中缓存不该再打上游: before=%d after=%d", firstHits, got)
	}
}

// 上游退化（「1 分类 1 频道 pID=111111」那种）按失败处理，且不动旧缓存。
func TestRefreshMiguTreeAll_degenerateKeepsCache(t *testing.T) {
	setupLiveCache(t)
	var degenerate int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/live/v2/tv-data/v-root" {
			// 根节点给 2 个分类：健康形态是 12 个，只有 1 个会被「入口退化」判掉
			_, _ = w.Write([]byte(`{"code":200,"body":{"liveList":[{"name":"央视","vomsID":"v-cctv"},{"name":"卫视","vomsID":"v-sat"}]}}`))
			return
		}
		if atomic.LoadInt32(&degenerate) == 1 {
			_, _ = w.Write([]byte(`{"code":200,"body":{"dataList":[{"name":"CCTV3综艺","pID":"111111"}]}}`))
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
	svc.SetRefreshPause("migu_refresh", 0)

	if res, err := svc.RefreshMiguTreeAll(context.Background()); err != nil || res.OK != 1 {
		t.Fatalf("首次预热应成功: %+v %v", res, err)
	}
	key := cache.KeyLiveMiguTree("v-root")
	before, ok := cache.Get[live.MiguTree](context.Background(), key)
	if !ok || len(before.Channels) == 0 {
		t.Fatal("首次预热后缓存应有频道")
	}

	atomic.StoreInt32(&degenerate, 1)
	res, err := svc.RefreshMiguTreeAll(context.Background())
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if res.Failed != 1 {
		t.Fatalf("退化响应应按失败处理, got Failed=%d", res.Failed)
	}
	after, ok := cache.Get[live.MiguTree](context.Background(), key)
	if !ok || len(after.Channels) != len(before.Channels) {
		t.Fatalf("退化响应不得覆盖旧缓存: before=%d after=%d", len(before.Channels), len(after.Channels))
	}
}

// 配置的接口间隔必须**真的落到执行上**（历史坑：豆瓣那边间隔只存库不生效）。
// 两个源 + 150ms 间隔 → 总耗时必然 ≥150ms；若间隔失效会近乎瞬时返回。
func TestRefreshChannelListsAll_respectsInterval(t *testing.T) {
	setupLiveCache(t)
	srv, _, _ := liveUpstream(t)
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源1", URL: srv.URL + "/a.m3u", State: entity.LiveSourceEnabled},
		2: {Id: 2, Name: "源2", URL: srv.URL + "/b.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.SetRefreshPause("live_channels_refresh", 150)

	start := time.Now()
	res, err := svc.RefreshChannelListsAll(context.Background())
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if res.OK != 2 {
		t.Fatalf("OK = %d, want 2", res.OK)
	}
	if elapsed < 140*time.Millisecond {
		t.Fatalf("接口间隔未生效：2 个源仅耗时 %v（应 ≥150ms）", elapsed)
	}
}

// ---- 接口间隔 ----

// 0 表示不等；ctx 取消时立即返回 false（任务能及时收尾，不会挂住调度）。
func TestPauseBetween(t *testing.T) {
	svc := NewLiveService(&fakeLiveSourceRepo{}, &fakeLiveStateRepo{}, live.NewClient())

	svc.SetRefreshPause("x", 0)
	start := time.Now()
	if !svc.pauseBetween(context.Background(), "x") {
		t.Fatal("0 间隔应返回 true")
	}
	if d := time.Since(start); d > 50*time.Millisecond {
		t.Fatalf("0 间隔不该等待, 实际 %v", d)
	}

	svc.SetRefreshPause("x", 120)
	start = time.Now()
	if !svc.pauseBetween(context.Background(), "x") {
		t.Fatal("正常等待应返回 true")
	}
	if d := time.Since(start); d < 100*time.Millisecond {
		t.Fatalf("应按配置等待 ≥100ms, 实际 %v", d)
	}

	// 未配置的任务类型走默认值，这里只验 ctx 取消能立刻打断
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if svc.pauseBetween(ctx, "unset") {
		t.Fatal("ctx 已取消应返回 false")
	}
}

// ---- 任务注册 ----

func TestLiveRefreshTaskDefs(t *testing.T) {
	svc := &LiveService{}
	defs := svc.TaskDefs()
	byKey := make(map[string]taskcenter.Def, len(defs))
	for _, d := range defs {
		byKey[d.Key] = d
	}

	cases := []struct {
		key      string
		typeName string
		interval int
		minIval  int
	}{
		{"builtin:live_channels_refresh", "live_channels_refresh", 500, 100},
		{"builtin:migu_refresh", "migu_refresh", 300, 50},
		{"builtin:epg_refresh", "epg_refresh", 1000, 200},
	}
	for _, c := range cases {
		d, ok := byKey[c.key]
		if !ok {
			t.Fatalf("缺少任务 %s", c.key)
		}
		if d.Type != c.typeName {
			t.Fatalf("%s Type = %q, want %q", c.key, d.Type, c.typeName)
		}
		// 预热任务**默认停用**（2026-12-03 用户确认）：会给源站带来持续流量，
		// 属上线口径反转，交运维显式开启；关着只是回到「首个访问者付延迟」。
		if d.Enabled {
			t.Fatalf("%s 应默认停用（预热不应上线即打外网）", c.key)
		}
		if d.DefaultSchedule == "" {
			t.Fatalf("%s 必须有默认调度", c.key)
		}
		if d.DefaultIntervalMs != c.interval || d.MinIntervalMs != c.minIval {
			t.Fatalf("%s interval = %d/%d, want %d/%d", c.key,
				d.DefaultIntervalMs, d.MinIntervalMs, c.interval, c.minIval)
		}
		// 间隔要能被用户改，否则「接口间隔」只是摆设
		hasInterval := false
		for _, f := range d.Editable {
			if f == taskcenter.FieldInterval {
				hasInterval = true
			}
		}
		if !hasInterval {
			t.Fatalf("%s 的 Editable 必须包含 interval", c.key)
		}
		if !isLiveRefreshTask(d.Type) {
			t.Fatalf("%s 应被识别为直播预热任务", c.key)
		}
	}

	// 复探不是「预热」：它的节奏由探源自身控制，不该被注入间隔
	if isLiveRefreshTask("live_reprobe") {
		t.Fatal("live_reprobe 不应被当成预热任务")
	}
}

// 注册链路：AttachLive 后三个预热任务必须真的出现在任务中心目录里。
//
// 只测 LiveService.TaskDefs() 是不够的 —— 注册环节漏接（或 AttachLive 没被调用）
// 时任务列表里根本没有它们，调度器也就永远不会跑。
func TestLiveRefreshTasksRegisteredInCatalog(t *testing.T) {
	svc := NewTaskCenterService(nil, nil, nil, nil, nil, nil, nil, nil, nil, nil,
		TaskCenterOptions{})
	svc.AttachLive(&LiveService{})

	got := make(map[string]taskcenter.Def)
	for _, d := range svc.Definitions() {
		got[d.Key] = d
	}
	for _, key := range []string{
		"builtin:live_channels_refresh", "builtin:migu_refresh", "builtin:epg_refresh",
	} {
		if _, ok := got[key]; !ok {
			t.Fatalf("任务中心目录缺少 %s（AttachLive 没接上？）", key)
		}
	}
	// 间隔可编辑是「接口间隔」能被用户调的前提
	d := got["builtin:migu_refresh"]
	if d.DefaultIntervalMs <= 0 {
		t.Fatalf("migu_refresh 默认间隔应 > 0, got %d", d.DefaultIntervalMs)
	}
}
