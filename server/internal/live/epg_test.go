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
			got, ok := parseXMLTVTime(c.in, nil)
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

// ---- 请求时裁剪 ----

func progList(n int) []EPGProgramme {
	out := make([]EPGProgramme, 0, n)
	for i := 0; i < n; i++ {
		start := int64(i) * 3600_000
		out = append(out, EPGProgramme{ChannelID: "c", StartMs: start, StopMs: start + 3600_000, Title: "P"})
	}
	return out
}

// 从「正在播」那条开始取：前面已播完的要丢掉（用户不关心历史）。
func TestProgrammesFrom_startsAtNow(t *testing.T) {
	list := progList(10)                            // 0..9 点，每档 1 小时
	got := ProgrammesFrom(list, 3*3600_000+1000, 4) // 3 点档正在播
	if len(got) != 4 {
		t.Fatalf("len = %d, want 4", len(got))
	}
	if got[0].StartMs != 3*3600_000 {
		t.Fatalf("首条应是正在播的 3 点档, got start=%d", got[0].StartMs)
	}
}

// 恰好落在 stop 边界：该档已结束，应从下一档开始（右开区间，与 Now() 同口径）。
func TestProgrammesFrom_exactlyAtStop(t *testing.T) {
	list := progList(10)
	got := ProgrammesFrom(list, 3*3600_000, 2) // 3 点档刚好结束
	if len(got) != 2 || got[0].StartMs != 3*3600_000 {
		t.Fatalf("边界不符: %+v", got)
	}
	// 2 点的 stop = 3 点，用 now=3 点：2 点档应被跳过
	if got[0].StartMs == 2*3600_000 {
		t.Fatal("已结束的档不应出现")
	}
}

// 不足 limit 条时返回剩余全部。
func TestProgrammesFrom_fewerThanLimit(t *testing.T) {
	list := progList(3)
	got := ProgrammesFrom(list, 0, 10)
	if len(got) != 3 {
		t.Fatalf("len = %d, want 3", len(got))
	}
}

// now 晚于全部节目 → 空（无当前/未来，前端不渲染）。
func TestProgrammesFrom_allEnded(t *testing.T) {
	list := progList(3)
	if got := ProgrammesFrom(list, 100*3600_000, 5); len(got) != 0 {
		t.Fatalf("应返回空, got %d", len(got))
	}
}

// 空输入 / 非法 limit 不 panic。
func TestProgrammesFrom_edge(t *testing.T) {
	if got := ProgrammesFrom(nil, 0, 5); got != nil {
		t.Fatal("nil 输入应返回 nil")
	}
	if got := ProgrammesFrom(progList(3), 0, 0); got != nil {
		t.Fatal("limit<=0 应返回 nil")
	}
}

// 同名台命中必须**确定**：Go 的 map 遍历顺序随机，不排序的话同一频道
// 在两次请求间可能命中不同 EPG 频道，节目单来回跳。
func TestMatchChannelID_deterministic(t *testing.T) {
	// 两个不同 id 的频道，display-name 归一化后相同（都指向 CCTV1）
	xml := `<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="zzz"><display-name>CCTV-1</display-name></channel>
  <channel id="aaa"><display-name>CCTV1</display-name></channel>
  <programme start="20261203180000 +0800" stop="20261203190000 +0800" channel="zzz"><title>A</title></programme>
</tv>`
	e, err := ParseXMLTV(strings.NewReader(xml))
	if err != nil {
		t.Fatalf("parse: %v", err)
	}
	first := e.MatchChannelID("", "", "cctv1")
	if first == "" {
		t.Fatal("应命中某个同名频道")
	}
	// 重复 50 次必须完全一致（map 顺序随机，不固定的话这里会飘）
	for i := 0; i < 50; i++ {
		if got := e.MatchChannelID("", "", "cctv1"); got != first {
			t.Fatalf("同名台命中不稳定: 第 %d 次 %q != %q", i, got, first)
		}
	}
	// 取字典序最小 id，保证可预期
	if first != "aaa" {
		t.Fatalf("应取 id 字典序最小者 aaa, got %q", first)
	}
}

// 重叠脏数据：一档长节目覆盖全时段，其内又叠了若干已结束的短节目。
//
// 注意：**不重叠**数据下旧实现也是对的（idx-1 就是唯一候选，不需要回看）——
// 这点我核过 sort.Search 语义后更正在前（报告原判断偏严）。真正的风险只在
// 上游给了交叠的节目表时：最后一个 start<=now 的节目已结束，真正包含 now 的
// 长节目落在更早的位置，固定回看 8 条够不着（整晚节目单会显示"当前无节目"）。
func TestNow_overlappingDataFindsCoveringProgramme(t *testing.T) {
	const longStop = int64(10_800_000) // 3 小时
	list := []EPGProgramme{
		{ChannelID: "c", StartMs: 0, StopMs: longStop, Title: "长节目"},
	}
	// 10 条 10 秒的短节目，都夹在长节目内部且**早已结束**
	for i := 0; i < 10; i++ {
		st := int64(1_000_000 + 100_000*i)
		list = append(list, EPGProgramme{
			ChannelID: "c", StartMs: st, StopMs: st + 10_000, Title: "短节目",
		})
	}
	e := &EPG{ByChannel: map[string][]EPGProgramme{"c": list}}

	// now 在所有短节目之后、长节目结束之前
	got, ok := e.Now("c", 2_000_000)
	if !ok || got.Title != "长节目" {
		t.Fatalf("应命中覆盖全时段的长节目, got ok=%v title=%q", ok, got.Title)
	}
}

// now 早于全部节目 → 无当前节目（不是命中第一条）。
func TestNow_beforeAllProgrammes(t *testing.T) {
	e := &EPG{ByChannel: map[string][]EPGProgramme{"c": {
		{ChannelID: "c", StartMs: 1000, StopMs: 2000, Title: "A"},
	}}}
	if _, ok := e.Now("c", 500); ok {
		t.Fatal("now 早于全部节目时不该命中")
	}
}

// 墙上时钟覆盖：文件自称 +0000，但实际是北京时间（epg.pw 的真实形态）。
func TestParseXMLTVTime_zoneOverride(t *testing.T) {
	bj := time.FixedZone("CST", 8*3600)
	// 20261204190000 +0000 → 声明 +08:00 后应等于「北京 19:00」这一刻，
	// 而不是「UTC 19:00」（= 北京次日 03:00）。
	got, ok := parseXMLTVTime("20261204190000 +0000", bj)
	if !ok {
		t.Fatal("应解析成功")
	}
	want := time.Date(2026, 12, 4, 19, 0, 0, 0, bj).UnixMilli()
	if got != want {
		t.Fatalf("got %d want %d（差 %d 小时）", got, want, (got-want)/3600000)
	}
	// 无声明（loc=nil）时保持原语义：按 +0000 解释
	plain, _ := parseXMLTVTime("20261204190000 +0000", nil)
	if plain == got {
		t.Fatal("无声明时不应被覆盖")
	}
	if diff := (plain - got) / 3600000; diff != 8 {
		t.Fatalf("未声明时应差 8 小时，实际差 %d", diff)
	}
}

// 14 位无偏移也要能按时区声明解释。
func TestParseXMLTVTime_zoneOverrideNoOffset(t *testing.T) {
	bj := time.FixedZone("CST", 8*3600)
	got, ok := parseXMLTVTime("20261204060000", bj)
	if !ok {
		t.Fatal("应解析成功")
	}
	want := time.Date(2026, 12, 4, 6, 0, 0, 0, bj).UnixMilli()
	if got != want {
		t.Fatalf("got %d want %d", got, want)
	}
}

func TestSplitEPGTZ(t *testing.T) {
	cases := []struct {
		name     string
		in       string
		wantBase string
		wantOff  int // 秒；0 表示无声明
		wantOK   bool
	}{
		{"无 fragment", "https://x/e.xml", "https://x/e.xml", 0, false},
		{"标准声明", "https://x/e.xml#tz=+08:00", "https://x/e.xml", 8 * 3600, true},
		{"小时声明", "https://x/e.xml#tz=8", "https://x/e.xml", 8 * 3600, true},
		{"带符号小时", "https://x/e.xml#tz=+8", "https://x/e.xml", 8 * 3600, true},
		{"负半小时", "https://x/e.xml#tz=-05:30", "https://x/e.xml", -(5*3600 + 1800), true},
		{"非法小时", "https://x/e.xml#tz=99", "https://x/e.xml", 0, false},
		{"非法文本", "https://x/e.xml#tz=abc", "https://x/e.xml", 0, false},
		{"其它 fragment", "https://x/e.xml#foo", "https://x/e.xml", 0, false},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			base, loc, ok := SplitEPGTZ(c.in)
			if base != c.wantBase {
				t.Fatalf("base=%q want %q", base, c.wantBase)
			}
			if ok != c.wantOK {
				t.Fatalf("ok=%v want %v", ok, c.wantOK)
			}
			if !ok {
				if loc != nil {
					t.Fatal("无声明时 loc 必须为 nil")
				}
				return
			}
			_, off := time.Now().In(loc).Zone()
			if off != c.wantOff {
				t.Fatalf("offset=%d want %d", off, c.wantOff)
			}
		})
	}
}
