package service

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"server/internal/domain/entity"
	"server/internal/live"
)

// 给已有 fake 补 ListAll（接口方法，聚合测试里没实现）。
func (f *fakeLiveSourceRepo) ListAll(_ context.Context) ([]entity.LiveSource, error) {
	out := make([]entity.LiveSource, 0, len(f.byID))
	for _, s := range f.byID {
		out = append(out, *s)
	}
	return out, nil
}

// epgKeys 只数**正缓存**键：`:prev` 是退化守卫的基准键，不是「给用户看的节目单」，
// 断言「只写成功那个源」时不该把它算进来（否则一源两键，用例会误报）。
func epgKeys(mr interface{ Keys() []string }) []string {
	out := make([]string, 0, len(mr.Keys()))
	for _, k := range mr.Keys() {
		if !strings.HasSuffix(k, ":prev") {
			out = append(out, k)
		}
	}
	return out
}

// 只刷「启用 + 配了 epg_url + 未被阶梯停用」的源；其余一律不参与（也不打上游）。
func TestRefreshEPGAll_onlyEligibleSources(t *testing.T) {
	mr := setupLiveCache(t)

	var hits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		atomic.AddInt32(&hits, 1)
		w.Header().Set("Content-Type", "text/xml")
		_, _ = w.Write([]byte(testEPGXML(t)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "启用+有EPG", URL: "http://x/1.m3u", State: entity.LiveSourceEnabled, EPGURL: srv.URL + "/epg.xml"},
		2: {Id: 2, Name: "启用+无EPG", URL: "http://x/2.m3u", State: entity.LiveSourceEnabled},
		3: {Id: 3, Name: "停用+有EPG", URL: "http://x/3.m3u", State: entity.LiveSourceDisabled, EPGURL: srv.URL + "/epg.xml"},
		4: {Id: 4, Name: "启用+阶梯停用中", URL: "http://x/4.m3u", State: entity.LiveSourceEnabled,
			EPGURL: srv.URL + "/epg.xml", DisabledUntil: 1 << 62},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	res, err := svc.RefreshEPGAll(context.Background())
	if err != nil {
		t.Fatalf("RefreshEPGAll: %v", err)
	}
	if res.Total != 1 || res.OK != 1 || res.Failed != 0 {
		t.Fatalf("结果不符: %+v（只应刷 1 个：启用+有EPG+未停用）", res)
	}
	if got := atomic.LoadInt32(&hits); got != 1 {
		t.Fatalf("上游请求次数 = %d，want 1（不该多打）", got)
	}
	if got := epgKeys(mr); len(got) != 1 {
		t.Fatalf("正缓存键数 = %d，want 1（只写成功那个源）: %v", len(got), got)
	}
}

// 刷新失败**不写不删**：旧缓存必须原样保留，否则一次源站抖动会让节目单消失一整天。
func TestRefreshEPGAll_failureKeepsOldCache(t *testing.T) {
	mr := setupLiveCache(t)

	var fail int32 // 0 = 正常，1 = 返回 500
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if atomic.LoadInt32(&fail) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "text/xml")
		_, _ = w.Write([]byte(testEPGXML(t)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源", URL: "http://x/1.m3u", State: entity.LiveSourceEnabled, EPGURL: srv.URL + "/epg.xml"},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	// 先成功一次，建立旧缓存
	if res, err := svc.RefreshEPGAll(context.Background()); err != nil || res.OK != 1 {
		t.Fatalf("首次刷新应成功: %+v %v", res, err)
	}
	keysBefore := epgKeys(mr)
	if len(keysBefore) != 1 {
		t.Fatalf("首次刷新后应有 1 个正缓存键, got %v", keysBefore)
	}

	// 再失败一次
	atomic.StoreInt32(&fail, 1)
	res, err := svc.RefreshEPGAll(context.Background())
	if err != nil {
		t.Fatalf("失败不应让整体报错: %v", err)
	}
	if res.Total != 1 || res.OK != 0 || res.Failed != 1 {
		t.Fatalf("失败结果不符: %+v", res)
	}
	if got := epgKeys(mr); len(got) != len(keysBefore) {
		t.Fatalf("失败不得改动缓存: before=%v after=%v", keysBefore, got)
	}
}

// 解析出 0 个频道算失败（避免把空文档缓存成「有节目单」）。
func TestRefreshEPGAll_emptyDocIsFailure(t *testing.T) {
	setupLiveCache(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`<?xml version="1.0"?><tv></tv>`))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "空表源", URL: "http://x/1.m3u", State: entity.LiveSourceEnabled, EPGURL: srv.URL + "/epg.xml"},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	res, err := svc.RefreshEPGAll(context.Background())
	if err != nil {
		t.Fatalf("err: %v", err)
	}
	if res.OK != 0 || res.Failed != 1 {
		t.Fatalf("空文档应记失败: %+v", res)
	}
}

// 任务注册元数据：默认停用（不能上线即拉外部 EPG）、每天 06:00。
func TestLiveTaskDefs_epgRefreshMeta(t *testing.T) {
	svc := &LiveService{}
	var found bool
	for _, d := range svc.TaskDefs() {
		if d.Key != "builtin:epg_refresh" {
			continue
		}
		found = true
		if d.Type != "epg_refresh" {
			t.Fatalf("Type = %q, want epg_refresh", d.Type)
		}
		// 2026-12-03 用户最终确认：三个预热任务**都默认停用**。
		// 理由：预热会持续打外网（EPG 一份全量 CN 明文 7.85MB / 12~14s），
		// 属于「上线即产生定时请求」的口径反转，交运维显式开启更稳妥。
		if d.Enabled {
			t.Fatal("epg_refresh 应默认停用（交运维显式开启）")
		}
		if d.DefaultSchedule != "daily:06:00" {
			t.Fatalf("调度 = %q, want daily:06:00", d.DefaultSchedule)
		}
	}
	if !found {
		t.Fatal("未注册 builtin:epg_refresh")
	}
}

// ============================ 默认节目单回落（2026-12-04「都补节目单」） ============================

func TestEpgURLFor_fallsBackToDefault(t *testing.T) {
	svc := &LiveService{}
	// 没设默认 + 源没配 → 空（= 不回落，前端不渲染）
	if got := svc.epgURLFor(&entity.LiveSource{Id: 1}); got != "" {
		t.Fatalf("no default: want empty, got %q", got)
	}
	// 设了默认 + 源没配 → 用默认
	svc.epgDefaultURL = "https://epg.example/e.xml"
	if got := svc.epgURLFor(&entity.LiveSource{Id: 1}); got != "https://epg.example/e.xml" {
		t.Fatalf("default: got %q", got)
	}
	// 源自己配了 → 自己的优先（不被默认覆盖）
	if got := svc.epgURLFor(&entity.LiveSource{Id: 1, EPGURL: " https://own.example/e.xml "}); got != "https://own.example/e.xml" {
		t.Fatalf("own wins: got %q", got)
	}
	// nil 源 → 空，不 panic
	if got := svc.epgURLFor(nil); got != "" {
		t.Fatalf("nil: got %q", got)
	}
}

func TestEPGDefaultURLFromEnv(t *testing.T) {
	t.Setenv(liveEPGDefaultURLEnv, "https://x.example/e.xml")
	if got := epgDefaultURLFromEnv(); got != "https://x.example/e.xml" {
		t.Fatalf("env override: got %q", got)
	}
	// 显式空串 = 关闭回落（不是「回落到内置值」）
	t.Setenv(liveEPGDefaultURLEnv, "")
	if got := epgDefaultURLFromEnv(); got != "" {
		t.Fatalf("empty env should disable fallback, got %q", got)
	}
}

// 源没配 epg_url 也要参与预热（否则首个访问者要自己等整份 XMLTV 抓取+解析）。
func TestRefreshEPGAll_defaultURLMakesSourceEligible(t *testing.T) {
	mr := setupLiveCache(t)

	var hits int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		atomic.AddInt32(&hits, 1)
		w.Header().Set("Content-Type", "text/xml")
		_, _ = w.Write([]byte(testEPGXML(t)))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "没配EPG", URL: "http://x/1.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	svc.epgDefaultURL = srv.URL + "/epg.xml"

	res, err := svc.RefreshEPGAll(context.Background())
	if err != nil {
		t.Fatalf("RefreshEPGAll: %v", err)
	}
	if res.Total != 1 || res.OK != 1 {
		t.Fatalf("默认节目单应让没配 epg_url 的源也参与: %+v", res)
	}
	if got := epgKeys(mr); len(got) != 1 {
		t.Fatalf("正缓存键数 = %d, want 1: %v", len(got), got)
	}
}
