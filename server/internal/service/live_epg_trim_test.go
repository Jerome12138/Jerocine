package service

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"server/internal/domain/entity"
	"server/internal/live"
)

// 接口必须按「正在播 + 接下来 N 条」裁剪，而不是把整段节目集全发出去。
// 这个用例防的是「ProgrammesFrom 写了但没接上」——接线漏了长度会是 40。
func TestLiveEPG_trimsProgrammes(t *testing.T) {
	setupLiveCache(t)

	// 造 40 档节目（每档 1 小时），基准取 10 小时前 → 当前正好落在第 10 档
	base := time.Now().UTC().Truncate(time.Hour).Add(-10 * time.Hour)
	var b strings.Builder
	b.WriteString(`<?xml version='1.0' encoding='UTF-8'?><tv><channel id="c1"><display-name>测试台</display-name></channel>`)
	for i := 0; i < 40; i++ {
		st := base.Add(time.Duration(i) * time.Hour).Format("20060102150405") + " +0000"
		sp := base.Add(time.Duration(i+1) * time.Hour).Format("20060102150405") + " +0000"
		fmt.Fprintf(&b, `<programme channel="c1" start="%s" stop="%s"><title>P%d</title></programme>`, st, sp, i)
	}
	b.WriteString(`</tv>`)
	body := b.String()

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/xml")
		_, _ = w.Write([]byte(body))
	}))
	defer srv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源", URL: "http://x/1.m3u", State: entity.LiveSourceEnabled, EPGURL: srv.URL + "/epg.xml"},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	resp, err := svc.LiveEPG(context.Background(), 1, "c1", "", "")
	if err != nil {
		t.Fatalf("LiveEPG: %v", err)
	}
	if len(resp.Programs) == 0 {
		t.Fatal("应有节目（当前时段未结束）")
	}
	if len(resp.Programs) > 24 {
		t.Fatalf("未裁剪：返回 %d 条（上限 24）", len(resp.Programs))
	}
	// 首条必须是「正在播或尚未开始」的：其 stop 必须晚于现在
	now := time.Now().UnixMilli()
	if resp.Programs[0].StopMs <= now {
		t.Fatalf("首条是已结束的节目（start=%d stop=%d now=%d）",
			resp.Programs[0].StartMs, resp.Programs[0].StopMs, now)
	}
	if resp.Now == nil {
		t.Fatal("now 应存在（当前有节目在播）")
	}
}

// 批量接口：一次拿全源频道，按 URL 对齐，未匹配的不出现。
func TestLiveEPGNow_batchByURL(t *testing.T) {
	setupLiveCache(t)
	xml := testEPGXML(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(xml))
	}))
	defer srv.Close()

	m3u := "#EXTM3U\n" +
		`#EXTINF:-1 tvg-id="cctv1" group-title="央视",CCTV-1 综合` + "\nhttp://s/1.m3u8\n" +
		`#EXTINF:-1 group-title="卫视",湖南卫视` + "\nhttp://s/2.m3u8\n"
	m3uSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(m3u))
	}))
	defer m3uSrv.Close()

	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		7: {Id: 7, Name: "带节目单", URL: m3uSrv.URL + "/list.m3u", EPGURL: srv.URL + "/epg.xml",
			State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())

	resp, err := svc.LiveEPGNow(context.Background(), 7)
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	// 只有 cctv1 能匹配上（湖南卫视没有 tvg-id、名字也对不上 display-name）
	if len(resp.Channels) != 1 {
		t.Fatalf("应只返回 1 条匹配频道, got %d: %+v", len(resp.Channels), resp.Channels)
	}
	item := resp.Channels[0]
	if item.URL != "http://s/1.m3u8" {
		t.Fatalf("URL = %q，应以频道地址为键", item.URL)
	}
	if item.Now == nil || item.Now.Title != "新闻联播" {
		t.Fatalf("Now = %+v, want 新闻联播", item.Now)
	}
	if item.Next == nil || item.Next.Title != "焦点访谈" {
		t.Fatalf("Next = %+v, want 焦点访谈", item.Next)
	}
}

// 未配 epg_url 的源：返回空数组，且不报错（前端按「无数据不渲染」处理）。
func TestLiveEPGNow_noEPGURL(t *testing.T) {
	setupLiveCache(t)
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		8: {Id: 8, Name: "无节目单", URL: "http://x/list.m3u", State: entity.LiveSourceEnabled},
	}}
	svc := NewLiveService(repo, &fakeLiveStateRepo{}, live.NewClient())
	resp, err := svc.LiveEPGNow(context.Background(), 8)
	if err != nil {
		t.Fatalf("err = %v", err)
	}
	if len(resp.Channels) != 0 {
		t.Fatalf("未配 EPG 应返回空, got %d", len(resp.Channels))
	}
}
