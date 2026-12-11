package domain

import "testing"

// NormalizeName: 去空白 / 去尾部别名 / 剔噪声词 / 去首尾标点 / "第N季"后缀截断。
// 按片名采集用它作 wd, 与匹配口径一致。
func TestNormalizeName(t *testing.T) {
	cases := map[string]string{
		"凡人修仙传":       "凡人修仙传",
		"凡人修仙传 ":      "凡人修仙传",   // 去空格
		" 庆余年 ":       "庆余年",     // 去首尾空格
		"斗罗大陆第二季绝世唐门": "斗罗大陆第二季", // 季后缀截断
		"名侦探柯南～剧场版～":  "名侦探柯南",   // 去尾部别名
		"【某某】":        "某某",      // 去首尾全角括号
	}
	for in, want := range cases {
		if got := NormalizeName(in); got != want {
			t.Errorf("NormalizeName(%q)=%q want %q", in, got, want)
		}
	}
}

// 噪声词剔除: 采集源把发行标记直接拼进片名时, 仍应与"干净片名"归一到同一个 key,
// 否则同一部片在各源之间匹配不上, 聚合不出多线路。
func TestNormalizeName_NoiseWords(t *testing.T) {
	cases := map[string]string{
		// 发布组前缀 + 分辨率 + 集数
		"[某某字幕组] 斗罗大陆 1080P 第01集": "斗罗大陆",
		"【某某字幕组】斗罗大陆 1080P":       "斗罗大陆",
		// 分辨率与画质标记连写(右边界不锚定, 故 "4KHDR" 也要能剔干净)
		"庆余年 第二季 4K HDR":    "庆余年第二季",
		"庆余年 第二季 1080Px265": "庆余年第二季",
		// 集数标记
		"火影忍者 第720话 1080P": "火影忍者",
		// 封装 + 体积
		"某某电影 MKV 2.5GB": "某某电影",
		// 字幕 / 语言包装
		"某某电影 国语中字":    "某某电影",
		"某某电影 简繁字幕 BD": "某某电影",
		// 更新进度
		"某某动漫 更新至120集": "某某动漫",
		"某某剧 全集":       "某某剧",
	}
	for in, want := range cases {
		if got := NormalizeName(in); got != want {
			t.Errorf("NormalizeName(%q)=%q want %q", in, got, want)
		}
	}
}

// 「季」只在「第N季」语境下才截断 —— 原实现 `季.*` 会把任意位置的「季」当截断点，
// 把「季节与城堡」截成「季」、「雨季来临」截成「雨季」、进而让不同影片算出同一个 key。
//
// 这条用例是 2026-12-11 线上缺陷的回归守卫（全量实测 544 部影片的归一结果曾因此错误）。
func TestNormalizeName_SeasonBoundary(t *testing.T) {
	cases := map[string]string{
		// 必须不截断：季不是季数标记
		"季节与城堡":       "季节与城堡",
		"雨季来临":        "雨季来临",
		"四季商人":        "四季商人",
		"女巫季节":        "女巫季节",
		"甜蜜的季节":       "甜蜜的季节",
		"季风婚宴":        "季风婚宴",
		"初入职场的我们·法医季": "初入职场的我们·法医季",
		// 必须截断：第N季之后的限定词（语言/画质/副标题）不参与匹配
		"僵尸道长第1季粤语":   "僵尸道长第1季",
		"僵尸道长第1季国语":   "僵尸道长第1季",
		"现在就出发第4季":    "现在就出发第4季",
		"斗罗大陆第二季绝世唐门": "斗罗大陆第二季",
		// 季数本身是区分位：不同季不得合并
		"某某第一季": "某某第一季",
		// 「最终季」不截断：进击的巨人 最终季 Part.2 / 完结篇前篇 / 后篇 是三部不同作品
		"进击的巨人 最终季 Part.2": "进击的巨人最终季Part.2",
		"进击的巨人最终季完结篇前篇":    "进击的巨人最终季完结篇前篇",
	}
	for in, want := range cases {
		if got := NormalizeName(in); got != want {
			t.Errorf("NormalizeName(%q)=%q want %q", in, got, want)
		}
	}
	// 不同季必须不等（防止截断把季数一起吃掉）
	if NormalizeName("某某第一季") == NormalizeName("某某第二季") {
		t.Fatal("第1季与第2季不得归一为同一 key")
	}
	// 「最终季」的三个不同作品不得归一为同一 key
	set := map[string]bool{
		NormalizeName("进击的巨人 最终季 Part.2"): true,
		NormalizeName("进击的巨人最终季完结篇前篇"):    true,
		NormalizeName("进击的巨人最终季完结篇后篇"):    true,
	}
	if len(set) != 3 {
		t.Fatalf("最终季三部作品被归一到 %d 个 key，应为 3: %v", len(set), set)
	}
}

// 季语义必须保留: "第N季"不属于噪声词 —— 若把它当噪声删掉,
// "某某第一季" 与 "某某第二季" 会被合并成同一部片。
func TestNormalizeName_SeasonKept(t *testing.T) {
	noise := []string{"1080P", "中字", "BD", "全集"}
	for _, n := range noise {
		if NormalizeName("某某第一季 "+n) != NormalizeName("某某第一季") {
			t.Errorf("噪声词 %q 不应影响分季: got %q", n, NormalizeName("某某第一季 "+n))
		}
	}
	if NormalizeName("某某第一季") == NormalizeName("某某第二季") {
		t.Fatal("不同季不应归一为同一 key")
	}
	if NormalizeName("某某第一季") == NormalizeName("某某") {
		t.Fatal("带季名不应与被剔掉季名等值(季是区分位)")
	}
}

// GenerateHashKey 复用 NormalizeName: 归一化后相同的名字 → 同一 match_key。
func TestGenerateHashKeyUsesNormalize(t *testing.T) {
	if GenerateHashKey("凡人修仙传") != GenerateHashKey("凡人修仙传 ") {
		t.Fatal("仅空格差异应归一化为同一 key")
	}
	if GenerateHashKey("斗罗大陆第二季绝世唐门") != GenerateHashKey("斗罗大陆第二季") {
		t.Fatal("季后缀差异应归一化为同一 key")
	}
	// 噪声词差异同样应落到同一 key(跨源聚合的核心诉求)
	if GenerateHashKey("某某电影 1080P 中字") != GenerateHashKey("某某电影") {
		t.Fatal("噪声词差异应归一化为同一 key")
	}
}

// 非片名的数字键(如豆瓣 ID)必须原样保留, 不能被子串规则误剔。
func TestNormalizeName_NumericKeyPreserved(t *testing.T) {
	for _, id := range []string{"1", "42", "12345", "0"} {
		if got := NormalizeName(id); got != id {
			t.Errorf("数字键 %q 不应被改动, got %q", id, got)
		}
	}
}
