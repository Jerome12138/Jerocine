package spider

import (
	"encoding/json"
	"strings"
	"testing"
)

// 淘片等源把数值型字段发成 JSON number —— 整页解析不能因此失败。
// 实测淘片: vod_year=2025、vod_douban_score=0、vod_score=0 都是数字(改一处漏一处就整页报结构异常)。
func TestFilmDetail_VodYearAcceptsNumberAndString(t *testing.T) {
	for _, body := range []string{
		`{"vod_id":1,"vod_name":"片","vod_year":2025}`,
		`{"vod_id":1,"vod_name":"片","vod_year":"2025"}`,
		`{"vod_id":1,"vod_name":"片","vod_year":null}`,
		`{"vod_id":1,"vod_name":"片","vod_douban_score":0,"vod_score":0}`,
		`{"vod_id":1,"vod_name":"片","vod_douban_score":8.5,"vod_score":"7.1"}`,
	} {
		var d filmDetail
		if err := json.Unmarshal([]byte(body), &d); err != nil {
			t.Fatalf("unmarshal %s: %v", body, err)
		}
		want := map[bool]string{true: "2025", false: ""}[strings.Contains(body, "2025")]
		if string(d.VodYear) != want {
			t.Fatalf("%s → VodYear=%q, 期望 %q", body, d.VodYear, want)
		}
	}
}

// 最大源(zuidapi)忽略 wd, 搜什么词都回最新更新列表 —— 不能被当成搜索结果展示。
func TestCheckSearchRelevance(t *testing.T) {
	zd := []SearchHit{
		{Name: "离异N母单"}, {Name: "暗潮之天下无贼"}, {Name: "沈太太今日要拆婚"},
	}
	if err := checkSearchRelevance(zd, "现在就出发"); err == nil || !strings.Contains(err.Error(), "不按关键字搜索") {
		t.Fatalf("与关键字无关的返回应判为不支持按名搜索, got %v", err)
	}
	if err := checkSearchRelevance(zd, "流浪地球"); err == nil {
		t.Fatal("同上: 任意关键字都不该通过")
	}

	// 真命中的两种情况: 候选名包含关键字 / 关键字包含候选名(搜「现在就出发第4季」命中「现在就出发」)
	real1 := []SearchHit{{Name: "现在就出发第四季"}, {Name: "现在就出发第三季"}}
	if err := checkSearchRelevance(real1, "现在就出发"); err != nil {
		t.Fatalf("包含关键字的候选应通过, got %v", err)
	}
	// 关键字比候选名长(搜「现在就出发第4季」命中「现在就出发」): 关键字包含候选名 → 算相关
	real2 := []SearchHit{{Name: "现在就出发"}}
	if err := checkSearchRelevance(real2, "现在就出发第4季"); err != nil {
		t.Fatalf("关键字包含候选名应算相关, got %v", err)
	}
	// 别名命中(实测 lz: 搜「Avatar」回「阿凡达2：水之道」，vod_sub 含 Avatar 2) → 也算相关，
	// 不能因只看片名就误判「该源不按关键字搜索」。
	aliasHit := []SearchHit{{Name: "阿凡达2：水之道", Alias: "阿凡达2 / 阿凡达2：水之道 / Avatar 2"}}
	if err := checkSearchRelevance(aliasHit, "Avatar"); err != nil {
		t.Fatalf("别名命中应算相关, got %v", err)
	}
	if err := checkSearchRelevance(aliasHit, "Avatar"); err != nil {
		t.Fatalf("别名大小写不敏感应算相关, got %v", err)
	}
	// 归一化后比较: 「第4季」≈「第四季」
	real3 := []SearchHit{{Name: "现在就出发第四季"}}
	if err := checkSearchRelevance(real3, "现在就出发第4季"); err != nil {
		t.Fatalf("归一化后应视为相关, got %v", err)
	}
	// 空结果不算「不支持」(由调用方按未搜到处理)
	if err := checkSearchRelevance(nil, "随便"); err != nil {
		t.Fatalf("空结果不应报不支持, got %v", err)
	}
}

// 纯文本响应: 错误里带上源站那句话(「暂不支持搜索」), 管理端能直接看出是源站限制。
func TestBadJSONBody_PlainTextIncludesSnippet(t *testing.T) {
	err := badJSONBody([]byte("暂不支持搜索"), "按名搜索")
	if err == nil || !strings.Contains(err.Error(), "暂不支持搜索") {
		t.Fatalf("错误应带上源返回原文, got %v", err)
	}
}

// 优质资源库(yzzy apijson)把 id 类数字全发成 JSON 字符串、把时间/豆瓣字段发成 null ——
// 整页解析不能因此失败(实测 vod_id="112603" / type_id="66" / vod_hits="105" / type_id_1=4)。
func TestFilmDetail_StringIDs(t *testing.T) {
	body := `{"code":1,"pagecount":5655,"total":113093,"list":[
		{"vod_id":"112603","type_id":"66","type_id_1":4,"type_name":"国产动漫","vod_name":"符文灵姝",
		 "vod_year":"2026","vod_hits":"105","vod_score":"5.2","vod_time":"2026-12-29 10:09:46",
		 "vod_time_add":null,"vod_douban_id":null,"vod_douban_score":null,
		 "vod_play_from":"1080zyk","vod_play_note":"",
		 "vod_play_url":"第01集$https://player.yzzyvip-35.com/a/index.m3u8#第02集$https://player.yzzyvip-35.com/b/index.m3u8"}]}`
	var dp filmDetailPage
	if err := json.Unmarshal([]byte(body), &dp); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	if len(dp.List) != 1 {
		t.Fatalf("list n = %d", len(dp.List))
	}
	d := dp.List[0]
	if int64(d.VodID) != 112603 || int64(d.TypeID) != 66 || int64(d.TypeID1) != 4 || int64(d.VodHits) != 105 {
		t.Fatalf("id fields: %+v", d)
	}
	if int64(d.VodTimeAdd) != 0 || int64(d.VodDouBanID) != 0 {
		t.Fatalf("null 数值字段应为 0: time_add=%d douban=%d", d.VodTimeAdd, d.VodDouBanID)
	}
	m := toMovie(d)
	if m.Mid != 112603 || m.Cid != 66 || m.Pid != 4 || m.Year != 2026 {
		t.Fatalf("toMovie: %+v", m)
	}
	if n := jsonEpisodeCount(d); n != 2 {
		t.Fatalf("jsonEpisodeCount = %d, want 2", n)
	}

	// 分类列表 / 列表页同源也是字符串数字(优质: class.type_id="1", list.vod_id="112340")。
	var lp filmListPage
	if err := json.Unmarshal([]byte(`{"code":1,"class":[{"type_id":"1","type_name":"电影"}],"list":[{"vod_id":"112340","vod_name":"片","type_id":"1"}]}`), &lp); err != nil {
		t.Fatalf("filmListPage unmarshal: %v", err)
	}
	cats := parseCategories(lp.Class)
	if len(cats) != 1 || cats[0].Id != 1 || cats[0].Name != "电影" {
		t.Fatalf("parseCategories: %+v", cats)
	}
	if lp.List[0].VodID != 112340 {
		t.Fatalf("filmBrief.VodID = %d", lp.List[0].VodID)
	}
}
