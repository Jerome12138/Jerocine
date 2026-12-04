package live

import "testing"

// 中文名映射（2026-12-04 用户要求「iptv-org 批量做中文名称映射」）。
//
// 钉住三件事：
//  1. 按 tvg-id 命中，且 id 的 @画质 后缀变化（@SD → @HD）不影响；
//  2. id 缺失时按频道名兜底（去掉画质/状态标记后匹配）；
//  3. 查不到官方中文名的境外台**返回空**，调用方沿用英文原名（宁缺勿错）。
func TestCNNameFor_byTvgID(t *testing.T) {
	cases := []struct{ tvg, name, want string }{
		{"CCTV1.cn@SD", "CCTV-1 (720p)", "CCTV-1 综合"},
		{"CCTV1.cn@HD", "CCTV-1 HD (1080p)", "CCTV-1 综合"}, // 画质后缀升级仍命中
		{"AnhuiTV.cn@SD", "Anhui TV (1080p)", "安徽卫视"},
		// 央视付费频道：名字里有 & 和空格，靠 id 命中不受影响
		{"CCTVGolfTennis.cn@HD", "CCTV-Golf & Tennis (1080p)", "CCTV-高尔夫网球"},
		{"CCTVWomensFashion.cn@SD", "CCTV-Women's Fashion SD (1080p)", "CCTV-女性时尚"},
		{"QTV1.cn@SD", "QTV-1", "青岛电视台 1 套"},
		{"DragonTVInternational.cn@SD", "Dragon TV International", "东方卫视国际"},
	}
	for _, c := range cases {
		if got := CNNameFor(c.tvg, c.name); got != c.want {
			t.Errorf("CNNameFor(%q,%q) = %q, want %q", c.tvg, c.name, got, c.want)
		}
	}
}

func TestCNNameFor_fallbackByCleanName(t *testing.T) {
	// 没有 tvg-id（或 iptv-org 改了 id）时按名字兜底：
	// 画质/状态标记要先剔掉，否则 "CCTV-1 (720p)" 匹配不上 "cctv-1"。
	cases := []struct{ name, want string }{
		{"CCTV-1 (720p)", "CCTV-1 综合"},
		{"CCTV-6 HD (1080p)", "CCTV-6 电影"},
		{"CCTV-8K HD (1080p)", "CCTV-8K 超高清"},
		{"Anhui TV (1080p)", "安徽卫视"},
		{"QTV-1", "青岛电视台 1 套"},
		{"VoA TV China (1080p)", "美国之音中文电视"},
	}
	for _, c := range cases {
		if got := CNNameFor("", c.name); got != c.want {
			t.Errorf("CNNameFor(\"\",%q) = %q, want %q", c.name, got, c.want)
		}
	}
}

func TestCNNameFor_unmappedKeepsEmpty(t *testing.T) {
	// 境外台/查不到官方名的：必须返回空，让调用方保留英文原名。
	// 这些不是「漏映射」，是刻意不译 —— 改了这条用例前先确认有官方中文名。
	for _, c := range []struct{ tvg, name string }{
		{"ABNChina.us@SD", "ABN China (720p)"},
		{"AndoTV.cn@SD", "Ando TV (1080p)"},
		{"BreadTV.cn@SD", "Bread TV (720p)"},
		{"HomePlus.ir@SD", "HomePlus"},
		{"AngelTV.in@Chinese", "Angel TV Chinese (720p)"},
	} {
		if got := CNNameFor(c.tvg, c.name); got != "" {
			t.Errorf("CNNameFor(%q,%q) = %q, want empty（未映射应保留原名）", c.tvg, c.name, got)
		}
	}
}

func TestCleanChannelName_stripsQualityAndStatus(t *testing.T) {
	cases := []struct{ in, want string }{
		{"CCTV-1 (720p)", "cctv-1"},
		{"CCTV-6 HD (1080p)", "cctv-6"},
		{"Baicheng TV [Geo-blocked]", "baicheng tv"},
		{"Chuxiong News Channel [Not 24/7]", "chuxiong news channel"},
		{"  Hebei   TV (2160p) ", "hebei tv"},
	}
	for _, c := range cases {
		if got := cleanChannelName(c.in); got != c.want {
			t.Errorf("cleanChannelName(%q) = %q, want %q", c.in, got, c.want)
		}
	}
}

func TestTvgIDBase_dropsQualitySuffix(t *testing.T) {
	cases := []struct{ in, want string }{
		{"CCTV1.cn@SD", "CCTV1.cn"},
		{"CCTV8K.cn@HD", "CCTV8K.cn"},
		{"AngelTV.in@Chinese", "AngelTV.in"},
		{"CCTV1.cn", "CCTV1.cn"},
		{"", ""},
	}
	for _, c := range cases {
		if got := tvgIDBase(c.in); got != c.want {
			t.Errorf("tvgIDBase(%q) = %q, want %q", c.in, got, c.want)
		}
	}
}

// 防呆：两张表都在、且键形态正确（tvg 表不带 @、name 表全小写）。
func TestCNNameTables_shape(t *testing.T) {
	if len(cnNamesByTvgID) == 0 || len(cnNamesByCleanName) == 0 {
		t.Fatal("映射表不应为空")
	}
	for k, v := range cnNamesByTvgID {
		if k != tvgIDBase(k) {
			t.Errorf("tvg 表 key 带了 @画质 后缀: %q", k)
		}
		if v == "" {
			t.Errorf("tvg 表 %q 映射到空串", k)
		}
	}
	for k, v := range cnNamesByCleanName {
		if k != cleanChannelName(k) {
			t.Errorf("name 表 key 未归一化（应小写且不含画质标记）: %q", k)
		}
		if v == "" {
			t.Errorf("name 表 %q 映射到空串", k)
		}
	}
}
