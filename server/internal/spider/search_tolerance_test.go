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
