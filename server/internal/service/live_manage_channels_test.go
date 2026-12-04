package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/live"
)

// ---- 后台频道列表（A1 缓存 / A2 咪咕分支 / A3 失败可区分 / 覆盖层不吃缓存） ----

// fakeLiveStateStore 会**真的落盘**的覆盖层仓储。
//
// 与既有 fakeLiveStateRepo 的区别：后者只把 Upsert 记到 upserts、ListBySource 永远返回
// 固定切片 —— 验不了「写完覆盖层立刻再读」这种时序（cacheInvalidatedOnOverride 需要）。
// 命名与嵌入方式沿用同款写法（只覆写被测方法，其余走嵌入接口）。
type fakeLiveStateStore struct {
	repository.LiveChannelStateRepository
	byURL map[string]entity.LiveChannelState
}

func newFakeLiveStateStore() *fakeLiveStateStore {
	return &fakeLiveStateStore{byURL: map[string]entity.LiveChannelState{}}
}

func (f *fakeLiveStateStore) ListBySource(context.Context, int64) ([]entity.LiveChannelState, error) {
	out := make([]entity.LiveChannelState, 0, len(f.byURL))
	for _, st := range f.byURL {
		out = append(out, st)
	}
	return out, nil
}

func (f *fakeLiveStateStore) Upsert(_ context.Context, st *entity.LiveChannelState) error {
	f.byURL[st.URL] = *st
	return nil
}

// m3uServer 只服务 m3u 的上游：计数 + 可切换成 500。
func m3uServer(t *testing.T, hits *int32, fail *int32) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		atomic.AddInt32(hits, 1)
		if fail != nil && atomic.LoadInt32(fail) == 1 {
			http.Error(w, "boom", http.StatusInternalServerError)
			return
		}
		_, _ = w.Write([]byte(refreshM3U))
	}))
	t.Cleanup(srv.Close)
	return srv
}

// hiddenOf 取某 url 在后台视图里的 hidden 标记（不存在返回 false+缺项标记）。
func hiddenOf(chs []LiveChannelManageView, url string) (hidden, found bool) {
	for _, v := range chs {
		if v.URL == url {
			return v.Hidden, true
		}
	}
	return false, false
}

// 后台读解析结果必须走缓存：连调两次只回源 1 次。
//
// 改造前 ListChannelsManage 每次调用 = 一次上游 Fetch（8s 超时），后台翻页/切分组
// 都在打源站；这是 A1 要修的主因。
func TestListChannelsManage_cachedNoRefetch(t *testing.T) {
	setupLiveCache(t)
	var hits int32
	up := m3uServer(t, &hits, nil)

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源", URL: up.URL + "/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	ctx := context.Background()

	first, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("首次后台读 err = %v", err)
	}
	if len(first.Channels) != 2 {
		t.Fatalf("首次后台读频道数 = %d, want 2（%+v）", len(first.Channels), first.Channels)
	}
	if first.FetchFailed {
		t.Fatal("正常源不得置 FetchFailed")
	}

	second, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("第二次后台读 err = %v", err)
	}
	if len(second.Channels) != 2 {
		t.Fatalf("第二次后台读频道数 = %d, want 2（缓存必须与首读一致）", len(second.Channels))
	}
	if got := atomic.LoadInt32(&hits); got != 1 {
		t.Fatalf("两次后台读应只回源 1 次（第二次命中 raw 缓存），实测 %d 次", got)
	}
}

// 咪咕源（kind=1）必须走频道树，且**不得**把 vomsID 当 m3u 地址去请求。
//
// 改造前没有 kind 分支：vomsID 被当 m3u 拉 → 必失败 → 后台只剩自定义频道。
func TestListChannelsManage_miguUsesTree(t *testing.T) {
	setupLiveCache(t)
	srv, m3uHits, treeHits := liveUpstream(t) // 同仓既有夹具：同时供 m3u 与频道树

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		9: {Id: 9, Name: "咪咕", URL: "v-root", State: entity.LiveSourceEnabled,
			Kind: entity.LiveSourceKindMigu},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.miguBase = srv.URL + "/live/v2/tv-data/"
	svc.miguEntries = []string{"v-root"} // fixture 只认这一个入口
	svc.SetRefreshPause("migu_refresh", 0)

	resp, err := svc.ListChannelsManage(context.Background(), 9)
	if err != nil {
		t.Fatalf("咪咕源后台读 err = %v", err)
	}
	if len(resp.Channels) == 0 {
		t.Fatal("咪咕源应返回树频道，实测 0 个")
	}
	if got := len(resp.Channels); got != 16 {
		t.Fatalf("咪咕源频道数 = %d, want 16（两个分类各 16 条，PID 去重后仍 16）", got)
	}
	for _, v := range resp.Channels {
		if !strings.HasPrefix(v.URL, "migu://") {
			t.Fatalf("咪咕频道地址应为 migu:// 虚拟地址, got %q", v.URL)
		}
	}
	if got := atomic.LoadInt32(m3uHits); got != 0 {
		t.Fatalf("咪咕源不得请求 m3u 地址（vomsID 不是播放列表）, 实测 %d 次", got)
	}
	if atomic.LoadInt32(treeHits) == 0 {
		t.Fatal("咪咕源应确实去拉了频道树")
	}
}

// 上游 500：置 FetchFailed 且不 panic；自定义频道仍要返回（它们是用户手加的，与上游无关）。
func TestListChannelsManage_fetchFailedFlag(t *testing.T) {
	setupLiveCache(t)
	var hits, fail int32
	atomic.StoreInt32(&fail, 1)
	up := m3uServer(t, &hits, &fail)

	const customURL = "http://custom.example.com/self.m3u8"
	store := newFakeLiveStateStore()
	store.byURL[customURL] = entity.LiveChannelState{
		SourceId: 1, URL: customURL, Name: "自建频道",
		IsCustom: entity.LiveChannelCustom, Hidden: entity.LiveChannelVisible,
	}
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "死源", URL: up.URL + "/dead.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, store, live.NewClient())

	resp, err := svc.ListChannelsManage(context.Background(), 1)
	if err != nil {
		t.Fatalf("拉取失败不该把错误抛给前端（应置 FetchFailed）, err = %v", err)
	}
	if !resp.FetchFailed {
		t.Fatal("上游 500 应置 FetchFailed=true（否则前端把失败显示成「0 频道」）")
	}
	if _, ok := hiddenOf(resp.Channels, customURL); !ok {
		t.Fatalf("自定义频道必须仍返回, got %+v", resp.Channels)
	}
	if atomic.LoadInt32(&hits) != 1 {
		t.Fatalf("应只回源 1 次, 实测 %d", atomic.LoadInt32(&hits))
	}
}

// 覆盖层不吃解析缓存：改 hidden 后立刻再读必须生效，且不因此多打一次上游。
//
// 分两步钉住两件事：
//   a) 只改覆盖层（不动 service 的失效逻辑）→ 新 hidden 立刻生效，上游计数不变
//      （证明「缓存的是解析结果，覆盖层每次实时叠加」这条设计成立）；
//   b) 走真实写入口 UpsertChannelState → 隐藏也立刻生效（写入口会清该源频道缓存，
//      允许一次回源，这里只断言读取结果正确 —— 见交付说明）。
func TestListChannelsManage_cacheInvalidatedOnOverride(t *testing.T) {
	setupLiveCache(t)
	var hits int32
	up := m3uServer(t, &hits, nil)

	store := newFakeLiveStateStore()
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源", URL: up.URL + "/a.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, store, live.NewClient())
	ctx := context.Background()

	base, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("首次后台读 err = %v", err)
	}
	if len(base.Channels) != 2 {
		t.Fatalf("首次后台读频道数 = %d, want 2", len(base.Channels))
	}
	hitsAfterBase := atomic.LoadInt32(&hits)

	// ---- a) 只改覆盖层：解析结果继续走缓存，新 hidden 立刻生效 ----
	hidURL := "http://s/1.m3u8" // refreshM3U 第一条
	store.byURL[hidURL] = entity.LiveChannelState{
		SourceId: 1, URL: hidURL, Hidden: entity.LiveChannelHidden,
	}
	afterDirect, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("覆盖层变更后后台读 err = %v", err)
	}
	hidden, found := hiddenOf(afterDirect.Channels, hidURL)
	if !found {
		t.Fatalf("后台视图必须仍列出被隐藏的解析频道（供后台开关）, got %+v", afterDirect.Channels)
	}
	if !hidden {
		t.Fatal("覆盖层 hidden=1 必须立刻生效（覆盖层不参与解析缓存）")
	}
	if afterDirect.FetchFailed {
		t.Fatal("覆盖层变更不得被当成拉取失败")
	}
	if got := atomic.LoadInt32(&hits); got != hitsAfterBase {
		t.Fatalf("只改覆盖层不该回源: before=%d after=%d", hitsAfterBase, got)
	}

	// ---- b) 走真实写入口：隐藏后立刻再读同样是 hidden ----
	showHidden := true
	if err := svc.UpsertChannelState(ctx, LiveChannelInput{
		SourceID: 1, URL: "http://s/2.m3u8", Hidden: &showHidden,
	}); err != nil {
		t.Fatalf("UpsertChannelState err = %v", err)
	}
	// 既有失效点（liveChanPatFmt）必须「零改动」就盖住 raw 键：不然后台会一直读到旧解析。
	rawKey := cache.KeyLiveChannelsRaw(1, cache.EpKeyOf(up.URL+"/a.m3u"))
	if _, ok := cache.Get[[]live.Channel](ctx, rawKey); ok {
		t.Fatalf("写覆盖层后该源频道缓存应被失效（含 raw 键 %s）", rawKey)
	}
	afterUpsert, err := svc.ListChannelsManage(ctx, 1)
	if err != nil {
		t.Fatalf("upsert 后后台读 err = %v", err)
	}
	hidden, found = hiddenOf(afterUpsert.Channels, "http://s/2.m3u8")
	if !found || !hidden {
		t.Fatalf("经 UpsertChannelState 隐藏后必须立刻生效: found=%v hidden=%v", found, hidden)
	}
}
