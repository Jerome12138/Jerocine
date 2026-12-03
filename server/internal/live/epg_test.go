package live

import (
	"strings"
	"testing"
	"time"
)

func TestParseXMLTVTime(t *testing.T) {
	// 2026-12-03 18:00:00 +0800 == 2026-12-03 10:00:00 UTC
	want := time.Date(2026, 12, 3, 10, 0, 0, 0, time.UTC).UnixMilli()

	cases := []struct {
		name string
		in   string
		want int64
		ok   bool
	}{
		{"标准带偏移", "20261203180000 +0800", want, true},
		{"负偏移", "20261203020000 -0800", want, true},
		{"零偏移", "20261203100000 +0000", want, true},
		{"无偏移按UTC", "20261203100000", want, true},
		{"横杠格式", "2026-12-03 18:00:00 +0800", want, true},
		{"多空格", "20261203180000   +0800", want, true},
		{"空串", "", 0, false},
		{"垃圾串", "not-a-time", 0, false},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			got, ok := parseXMLTVTime(c.in)
			if ok != c.ok {
				t.Fatalf("ok=%v want %v (in=%q)", ok, c.ok, c.in)
			}
			if ok && got != c.want {
				t.Fatalf("got %d want %d (in=%q)", got, c.want, c.in)
			}
		})
	}
}

const sampleXMLTV = `<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="cctv1"><display-name>CCTV-1 综合</display-name></channel>
  <channel id="cctv5"><display-name>CCTV-5 体育</display-name></channel>
  <channel id="hunan"><display-name>湖南卫视</display-name></channel>
  <programme start="20261203180000 +0800" stop="20261203190000 +0800" channel="cctv1">
    <title>新闻联播</title><desc>时政要闻</desc>
  </programme>
  <programme start="20261203190000 +0800" stop="20261203200000 +0800" channel="cctv1">
    <title>焦点访谈</title>
  </programme>
  <programme start="20261203173000 +0800" stop="20261203183000 +0800" channel="cctv5">
    <title>体育新闻</title>
  </programme>
  <!-- 坏数据：时间非法，应被丢弃 -->
  <programme start="bad" stop="20261203190000 +0800" channel="cctv1"><title>坏节目</title></programme>
  <!-- 坏数据：stop 早于 start，应被丢弃 -->
  <programme start="20261203200000 +0800" stop="20261203190000 +0800" channel="cctv1"><title>倒挂</title></programme>
  <!-- 坏数据：无标题，应被丢弃 -->
  <programme start="20261203200000 +0800" stop="20261203210000 +0800" channel="cctv1"><title></title></programme>
</tv>`

func TestParseXMLTV(t *testing.T) {
	epg, err := ParseXMLTV(strings.NewReader(sampleXMLTV))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if got := len(epg.ByChannel["cctv1"]); got != 2 {
		t.Fatalf("cctv1 programmes = %d, want 2（3 条坏数据应被丢弃）", got)
	}
	if got := len(epg.ByChannel["cctv5"]); got != 1 {
		t.Fatalf("cctv5 programmes = %d, want 1", got)
	}
	// 排序：按 start 升序
	l := epg.ByChannel["cctv1"]
	if !(l[0].StartMs < l[1].StartMs) {
		t.Fatalf("programmes not sorted: %d then %d", l[0].StartMs, l[1].StartMs)
	}
	if l[0].Title != "新闻联播" || l[0].Desc != "时政要闻" {
		t.Fatalf("first programme = %+v", l[0])
	}
	if epg.DisplayNames["cctv1"] != "CCTV-1 综合" {
		t.Fatalf("display name = %q", epg.DisplayNames["cctv1"])
	}
}

func TestParseXMLTV_empty(t *testing.T) {
	epg, err := ParseXMLTV(strings.NewReader(`<tv></tv>`))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	if epg == nil || len(epg.ByChannel) != 0 {
		t.Fatalf("want non-nil empty EPG")
	}
}

func TestMatchChannelID(t *testing.T) {
	epg, err := ParseXMLTV(strings.NewReader(sampleXMLTV))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}

	// ① tvg-id 直接命中
	if got := epg.MatchChannelID("cctv1", "", "随便什么名字"); got != "cctv1" {
		t.Fatalf("tvg-id match got %q", got)
	}
	// ② tvg-name 精确命中 display-name
	if got := epg.MatchChannelID("", "CCTV-5 体育", ""); got != "cctv5" {
		t.Fatalf("tvg-name match got %q", got)
	}
	// ③ 归一化：去空格 + 去画质后缀
	if got := epg.MatchChannelID("", "", "cctv5体育 高清"); got != "cctv5" {
		t.Fatalf("normalized match got %q", got)
	}
	// 全不命中：宁缺勿错
	if got := epg.MatchChannelID("nonexistent", "不存在台", "也不存在"); got != "" {
		t.Fatalf("should not match, got %q", got)
	}
}

func TestNowNext(t *testing.T) {
	epg, err := ParseXMLTV(strings.NewReader(sampleXMLTV))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	// 18:30 +0800 = 10:30 UTC
	at := time.Date(2026, 12, 3, 10, 30, 0, 0, time.UTC).UnixMilli()

	now, ok := epg.Now("cctv1", at)
	if !ok || now.Title != "新闻联播" {
		t.Fatalf("Now = %+v ok=%v, want 新闻联播", now, ok)
	}
	next, ok := epg.Next("cctv1", at)
	if !ok || next.Title != "焦点访谈" {
		t.Fatalf("Next = %+v ok=%v, want 焦点访谈", next, ok)
	}
	// 节目间隙（两档之间无节目）：Now 应为 false，不硬凑
	gap := time.Date(2026, 12, 3, 12, 30, 0, 0, time.UTC).UnixMilli() // 20:30 +0800
	if _, ok := epg.Now("cctv1", gap); ok {
		t.Fatalf("gap should have no current programme")
	}
	// 未知频道
	if _, ok := epg.Now("nope", at); ok {
		t.Fatalf("unknown channel should be false")
	}
}

func TestNow_overlapCrossMidnight(t *testing.T) {
	// 23:30 → 00:30 跨天节目，次日 00:10 仍应命中
	xml := `<tv>
  <channel id="c"><display-name>C</display-name></channel>
  <programme start="20261203233000 +0800" stop="20261204003000 +0800" channel="c"><title>午夜剧场</title></programme>
</tv>`
	epg, err := ParseXMLTV(strings.NewReader(xml))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	at := time.Date(2026, 12, 3, 16, 10, 0, 0, time.UTC).UnixMilli() // 次日 00:10 +0800
	now, ok := epg.Now("c", at)
	if !ok || now.Title != "午夜剧场" {
		t.Fatalf("cross-midnight Now = %+v ok=%v", now, ok)
	}
}
