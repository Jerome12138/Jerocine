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
