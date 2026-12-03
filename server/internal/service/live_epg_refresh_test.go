package service

import (
	"context"
	"net/http"
	"net/http/httptest"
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
	if len(mr.Keys()) != 1 {
		t.Fatalf("缓存键数 = %d，want 1（只写成功那个源）: %v", len(mr.Keys()), mr.Keys())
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
	keysBefore := mr.Keys()
	if len(keysBefore) != 1 {
		t.Fatalf("首次刷新后应有 1 个缓存键, got %v", keysBefore)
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
	if got := mr.Keys(); len(got) != len(keysBefore) {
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
		// 2026-12-03 用户要求「频道列表与节目单都做任务中心定时拉取」：
		// 因此 epg_refresh 改为**默认启用**（此前默认停用，理由是不主动打外网）。
		// 不想让服务器访问外部 EPG 时，在任务中心关掉即可 —— 关掉只是回到
		// 「首个访问者承担抓取延迟」，功能不受影响。
		if !d.Enabled {
			t.Fatal("epg_refresh 应默认启用（定时预热是本次改动的目的）")
		}
		if d.DefaultSchedule != "daily:06:00" {
			t.Fatalf("调度 = %q, want daily:06:00", d.DefaultSchedule)
		}
	}
	if !found {
		t.Fatal("未注册 builtin:epg_refresh")
	}
}
