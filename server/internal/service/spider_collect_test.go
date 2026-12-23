package service

import (
	"testing"

	"server/internal/spider"
)

// pickExactHits: 仅保留归一化片名(NormalizeName)与关键字完全相同的命中。
func TestPickExactHits(t *testing.T) {
	hits := []spider.SearchHit{
		{SourceVodID: 1, Name: "凡人修仙传"},
		{SourceVodID: 2, Name: "凡人修仙传 第一季"},  // 季后缀归一化为"凡人修仙传季" → 不等
		{SourceVodID: 3, Name: "凡人修仙传（重制版）"}, // 别名/括号 → 不等
		{SourceVodID: 4, Name: "凡人修仙传 "},     // 仅尾空格 → 归一化后相等
	}
	got := pickExactHits(hits, "凡人修仙传")
	if len(got) != 2 {
		t.Fatalf("精确命中应为 2(id 1 与 4), got %d: %+v", len(got), got)
	}
	if got[0].SourceVodID != 1 || got[1].SourceVodID != 4 {
		t.Fatalf("精确命中顺序/内容不符: %+v", got)
	}
}

// 关键字本身带空格也应归一化后比较(搜索口径与匹配口径一致)。
func TestPickExactHits_KeywordNormalized(t *testing.T) {
	hits := []spider.SearchHit{
		{SourceVodID: 1, Name: "庆余年"},
		{SourceVodID: 2, Name: "庆余年2"},
	}
	got := pickExactHits(hits, "  庆余年  ")
	if len(got) != 1 || got[0].SourceVodID != 1 {
		t.Fatalf("带空格关键字应归一化后精确匹配 id 1, got %+v", got)
	}
}

// 无任何精确命中(仅模糊)→ 空(上层据此返回 candidates 交前端选)。
func TestPickExactHits_NoneExact(t *testing.T) {
	hits := []spider.SearchHit{
		{SourceVodID: 1, Name: "斗罗大陆动画版"},
		{SourceVodID: 2, Name: "斗罗大陆真人版"},
	}
	if got := pickExactHits(hits, "斗罗大陆"); len(got) != 0 {
		t.Fatalf("无精确命中应为空, got %+v", got)
	}
}

// searchKeywordVariants: 阿拉伯→中文序号归一补搜（"现在就出发第4季" → "现在就出发第四季"）。
func TestSearchKeywordVariants(t *testing.T) {
	got := searchKeywordVariants(" 现在就出发第4季 ")
	if len(got) != 2 || got[0] != "现在就出发第4季" || got[1] != "现在就出发第四季" {
		t.Fatalf("变体不符: %#v", got)
	}
	// 已归一（中文序号）→ 不重复补搜
	if v := searchKeywordVariants("现在就出发第四季"); len(v) != 1 {
		t.Fatalf("已是归一形态不应再补变体: %#v", v)
	}
	// 空串 → 空
	if v := searchKeywordVariants("   "); len(v) != 1 || v[0] != "" {
		t.Fatalf("空关键字: %#v", v)
	}
}

// mergeSearchHits: 两批合并按 SourceVodID 去重，先到的排前。
func TestMergeSearchHits(t *testing.T) {
	a := []spider.SearchHit{{SourceVodID: 1, Name: "A"}, {SourceVodID: 2, Name: "B"}}
	b := []spider.SearchHit{{SourceVodID: 2, Name: "B2"}, {SourceVodID: 3, Name: "C"}}
	got := mergeSearchHits(a, b)
	if len(got) != 3 {
		t.Fatalf("去重后应 3 条, got %d: %+v", len(got), got)
	}
	if got[1].Name != "B" || got[2].SourceVodID != 3 {
		t.Fatalf("顺序/内容不符: %+v", got)
	}
	if len(mergeSearchHits(a, nil)) != 2 {
		t.Fatalf("b 为空应原样返回 a")
	}
	// id=0(旧行/解析缺 id) 不能按 0 去重: 否则多条无 id 命中会被误折叠成一条
	z := []spider.SearchHit{{SourceVodID: 0, Name: "甲"}, {SourceVodID: 0, Name: "乙"}}
	if n := len(mergeSearchHits(z, nil)); n != 2 {
		t.Fatalf("id=0 的命中不应被折叠, got %d", n)
	}
}
