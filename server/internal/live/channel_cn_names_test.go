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

// ---- 2026-12-04 覆盖率守卫：iptv-org cn.m3u 的 65 个未映射 tvg-id 全量钉死 ----
//
// 为什么值得写死 65 行清单：这张表的价值就是「覆盖率」，而覆盖率只会在**上游新增
// 频道**时悄悄下降（没人报错、页面只是多出几个英文名）。这条用例把当时的全量快照
// 固化下来，任何人改错一条、或误删条目，都会红。
//
// 分三类（对应方案文档 docs/功能方案/方案-直播频道中文名映射-2026-12-04.md §4）：
//
//	A 规则推导  —— 只限「XX Satellite TV/Channel → XX卫视」（语义确定）
//	B 手工定名  —— 逐个核对官方名后写进表
//	C 境外台    —— **必须为空**（保持英文，宁缺勿错）
//	D 待核      —— 暂为空（HighChannelTV 无法确认是甘肃卫视还是独立频道）
func TestCNNameFor_coverageSnapshot_20261204(t *testing.T) {
	// name 用上游真实写法（含画质/状态标记），验证清洗 + 匹配整条链路。
	type c struct{ tvg, name, want string }
	cases := []c{
		// ---- A：卫星频道，规则推导 ----
		{"BeijingSatelliteTV.cn@SD", "Beijing Satellite TV [Not 24/7]", "北京卫视"},
		{"BeijingSatelliteTV.cn@HD", "Beijing Satellite TV HD (1080p)", "北京卫视"},
		{"BingtuanSatelliteTV.cn@SD", "Bingtuan Satellite TV (540p) [Not 24/7]", "兵团卫视"},
		{"JiangsuSatelliteTV.cn@SD", "Jiangsu Satellite TV (1080p)", "江苏卫视"},
		{"NingxiaSatelliteChannel.cn@SD", "Ningxia Satellite Channel (576p)", "宁夏卫视"}, // Channel 变体
		{"ShandongSatelliteTV.cn@SD", "Shandong Satellite TV (720p)", "山东卫视"},
		{"SichuanSatelliteTV.cn@SD", "Sichuan Satellite TV (576p)", "四川卫视"},
		{"YanbianSatelliteTV.cn@SD", "Yanbian Satellite TV (576p)", "延边卫视"},
		{"YunnanSatelliteTV.cn@SD", "Yunnan Satellite TV (1080p)", "云南卫视"},
		{"ZhejiangSatelliteTV.cn@SD", "Zhejiang Satellite TV (1080p)", "浙江卫视"},

		// ---- B：手工定名（省市地面频道） ----
		{"ChuzhouNewsChannel.cn@SD", "Chuzhou News Channel (1080p)", "滁州新闻综合频道"},
		{"ChuzhouPublicChannel.cn@SD", "Chuzhou Public Channel (400p)", "滁州公共频道"},
		{"ChuzhouScienceEducationChannel.cn@SD", "Chuzhou Science & Education Channel (400p)", "滁州科教频道"},
		{"DunhuangTV.cn@SD", "Dunhuang TV (1080p)", "敦煌电视台"},
		{"HeilongjiangTV.cn@SD", "Heilongjiang TV (1080p)", "黑龙江卫视"},
		{"HezhengTV.cn@SD", "Hezheng TV", "和政电视台"},
		{"HunanNewsChannel.cn@SD", "Hunan News Channel [Geo-blocked]", "湖南新闻频道"},
		{"HunanPoliticsLawChannel.cn@SD", "Hunan Politics & Law Channel [Geo-blocked]", "湖南政法频道"},
		{"HunanWomensChannel.cn@SD", "Hunan Womens Channel [Geo-blocked]", "湖南女性频道"},
		{"JiangsuCityChannel.cn@SD", "Jiangsu City Channel (576p)", "江苏城市频道"}, // 江xi 是「都市」，江su 是「城市」
		{"JiangsuEducationalChannel.cn@SD", "Jiangsu Educational Channel (576p)", "江苏教育频道"},
		{"JiangsuMovieChannel.cn@SD", "Jiangsu Movie Channel (576p)", "江苏影视频道"}, // Movie → 影视
		{"JiangsuPublicNewsChannel.cn@SD", "Jiangsu Public & News Channel (576p)", "江苏公共·新闻频道"},
		{"JiangsuSportsLeisureChannel.cn@SD", "Jiangsu Sports & Leisure Channel (576p)", "江苏体育休闲频道"},
		{"JiangsuVarietyChannel.cn@SD", "Jiangsu Variety Channel (576p) [Not 24/7]", "江苏综艺频道"},
		{"JiuquanTVNewsComprehensiveChannel.cn@SD", "Jiuquan TV News Comprehensive Channel (576p)", "酒泉新闻综合频道"},
		{"KangbaTV.cn@SD", "Kangba TV", "康巴卫视"}, // 州级但叫卫视
		{"LiangshanTV.cn@SD", "Liangshan TV [Not 24/7]", "凉山电视台"},
		{"LiaoningTV.cn@SD", "Liaoning TV (1080p)", "辽宁卫视"},
		{"NeiMonggolTV2MongolianCultureChannel.cn@SD", "Nei Monggol TV 2 Mongolian Culture Channel", "内蒙古蒙语文化频道"},
		{"PingxiangTVNewsChannel.cn@SD", "Pingxiang TV News Channel (576p) [Not 24/7]", "萍乡新闻综合频道"},
		{"ShandongTVAgriculturalScienceChannel.cn@SD", "Shandong TV Agricultural Science Channel (406p) [Geo-blocked]", "山东农科频道"},
		{"ShandongTVChildrensChannel.cn@SD", "Shandong TV Children's Channel (406p) [Geo-blocked]", "山东少儿频道"},
		{"ShandongTVLifeChannel.cn@SD", "Shandong TV Life Channel (1080p) [Geo-blocked]", "山东生活频道"},
		{"ShandongTVQiluChannel.cn@SD", "Shandong TV Qilu Channel (1080p) [Geo-blocked]", "山东齐鲁频道"},
		{"ShandongTVSportsChannel.cn@SD", "Shandong TV Sports Channel (1080p) [Geo-blocked]", "山东体育频道"},
		{"ShandongTVVarietyChannel.cn@SD", "Shandong TV Variety Channel (406p) [Geo-blocked]", "山东综艺频道"},
		{"SichuanTVWomenandChildrenChannel.cn@SD", "Sichuan TV Women and Children Channel (720p) [Not 24/7]", "四川妇女儿童频道"},
		{"XianBusinessInformationChannel.cn@SD", "Xi'an Business Information Channel (180p) [Not 24/7]", "西安商务资讯频道"},
		{"XianSilkRoadChannel.cn@SD", "Xi'an Silk Road Channel (404p) [Not 24/7]", "西安丝路频道"},
		{"XuzhouEconomicLifeChannel.cn@SD", "Xuzhou Economic Life Channel (1080p)", "徐州经济生活频道"},
		{"ZhejiangChildrensChannel.cn@SD", "Zhejiang Children's Channel", "浙江少儿频道"},
		{"ZhejiangEconomicChannel.cn@SD", "Zhejiang Economic Channel", "浙江经济频道"},
		{"ZhejiangEducationTechnologyChannel.cn@SD", "Zhejiang Education Technology Channel", "浙江教育科技频道"},
		{"ZhejiangMinshengLeisure.cn@SD", "Zhejiang Minsheng Leisure", "浙江民生休闲频道"},

		// ---- B：品牌/付费频道 ----
		{"BRTVKakuChildrensChannel.cn@SD", "BRTV Kaku Childrens Channel", "北京卡酷少儿"},
		{"CCTV4K.cn@HD", "CCTV-4K HD (1080p)", "CCTV-4K 超高清"},
		{"CCTVPlus1.cn@SD", "CCTV+ 1 (600p) [Not 24/7]", "CCTV+ 1"},
		{"CCTVPlus2.cn@SD", "CCTV+ 2 (600p) [Not 24/7]", "CCTV+ 2"},
		{"CETV1.cn@SD", "CETV-1 (576p)", "中国教育电视台一套"},
		{"CETV2.cn@SD", "CETV-2 (576p)", "中国教育电视台二套"},
		{"CHCAction.cn@SD", "CHC Action (1080p)", "CHC 动作电影频道"},
		{"CHCHomeTheater.cn@SD", "CHC Home Theater (1080p)", "CHC 家庭影院"},
		{"ChinaWeatherChannel.cn@SD", "China Weather Channel (576p) [Not 24/7]", "中国气象频道"},
		{"CNDFilmDiscoveryChannel.cn@SD", "CND Film Discovery Channel (576p)", "发现之旅频道"},
		{"CNDFilmMiddleSchoolChannel.cn@SD", "CND Film Middle School Channel", "中学生频道"},
		{"DocumentaryHumanitiesChannel.cn@SD", "Documentary Humanities Channel (1080p)", "纪实人文频道"},
		{"FengshangShoppingChannel.cn@SD", "Fengshang Shopping Channel (1080p)", "风尚购物频道"},
		{"GoldenEagleCartoon.cn@SD", "Golden Eagle Cartoon (576p)", "金鹰卡通"},
		{"YouManCartoonChannel.cn@SD", "You Man Cartoon Channel (576p)", "优漫卡通"},

		// ---- C：境外台，必须保持空（调用方沿用英文） ----
		{"ABNChina.us@SD", "ABN China (720p)", ""},
		{"AndoTV.cn@SD", "Ando TV (1080p)", ""},
		{"AngelTV.in@Chinese", "Angel TV Chinese (720p)", ""},
		{"BreadTV.cn@SD", "Bread TV (720p)", ""},
		{"HomePlus.ir@SD", "HomePlus", ""},

		// ---- D：待核，暂保持空 ----
		// HighChannelTV 的 logo 借用甘肃卫视台标，但 iptv-org 另有独立的 GansuTV.cn 条目，
		// 无法确认它是甘肃卫视还是甘肃某高清频道 —— 宁缺勿错，先留英文。
		{"HighChannelTV.cn@SD", "High Channel TV (1080p)", ""},
	}

	for _, k := range cases {
		if got := CNNameFor(k.tvg, k.name); got != k.want {
			t.Errorf("CNNameFor(%q, %q) = %q, want %q", k.tvg, k.name, got, k.want)
		}
	}
}

// 规则只负责卫星频道这一种模式；其它形态一律不猜。
//
// 这条守的是「不要偷偷把规则扩到 XX TV / XX City Channel」——那些同英文不同译法，
// 扩过去就会产错名（见 cnSatelliteRegions 注释）。
func TestSatelliteCnName_onlySatellitePattern(t *testing.T) {
	// 不该被规则命中的（哪怕地名认识）
	for _, name := range []string{
		"Beijing TV",                // 省级但也有「电视台」形态，规则不得插手
		"Siping TV",                 // 四平电视台
		"Jiangsu City Channel",      // 江苏城市频道（成对的是江西都市）
		"Jiangsu Movie Channel",     // 江苏影视频道
		"Shandong Satellite",        // 缺 TV/Channel
		"Beijing Satellite",         // 缺后缀
		"Heilongjiang Satellite TV", // 地名不在白名单（该条靠表命中）
	} {
		if got := satelliteCnName(cleanChannelName(name)); got != "" {
			t.Errorf("satelliteCnName(%q) = %q, 规则不应命中该形态", name, got)
		}
	}
	// 该命中的
	for name, want := range map[string]string{
		"Beijing Satellite TV":        "北京卫视",
		"Ningxia Satellite Channel":   "宁夏卫视",
		"Yunnan Satellite TV (1080p)": "云南卫视",
	} {
		if got := satelliteCnName(cleanChannelName(name)); got != want {
			t.Errorf("satelliteCnName(%q) = %q, want %q", name, got, want)
		}
	}
}

// 有意保留英文的频道：不算漏译，且**不得**编出中文名。
//
// 这些是境外台与暂无权威中文名的台。若它们被算进「未译名」，后台会永远显示
// 「未译名 6」，运维每次都得重新判「是不是忘了补」。
func TestIsLatinKept(t *testing.T) {
	for _, id := range []string{
		"ABNChina.us",
		"AndoTV.cn",
		"AngelTV.in",
		"BreadTV.cn",
		"HomePlus.ir",
		"HighChannelTV.cn",
	} {
		if !IsLatinKept(id) {
			t.Errorf("IsLatinKept(%q) = false, want true", id)
		}
		// @画质 后缀也要能认出来（tvg-id 原样带后缀下发）
		if !IsLatinKept(id + "@SD") {
			t.Errorf("IsLatinKept(%q) 未剥 @画质 后缀", id+"@SD")
		}
		// 保留英文 ≠ 编个中文名：CNNameFor 必须返回空，调用方沿用原名
		if got := CNNameFor(id, "Whatever Name"); got != "" {
			t.Errorf("CNNameFor(%q) = %q, 保留英文的频道不应产出中文名", id, got)
		}
	}
	// 反向：已入表的不能误标成「保留英文」，否则会被排除在统计外却仍显示中文名
	for _, id := range []string{"CCTV1.cn", "CCTVPlus1.cn", "BeijingSatelliteTV.cn"} {
		if IsLatinKept(id) {
			t.Errorf("IsLatinKept(%q) = true, 已入表条目不应标为保留英文", id)
		}
	}
	if IsLatinKept("") {
		t.Error("空 tvg-id 不应为保留英文")
	}
}

// ---- HasHan：判断「这个频道名已经不需要翻译」 ----
//
// 上游并非只有 iptv-org 的英文名：咪咕内置源的频道名本身就是中文
// （`CCTV1综合` / `东方卫视`），既无 tvg-id 也不在内置表里。若只按
// 「表命中 or 人工覆盖」判 mapped，后台会把整整一源的中文频道列进「未译名」。
func TestHasHan(t *testing.T) {
	yes := []string{
		"CCTV1综合", // 咪咕真实写法：拉丁 + 汉字混排
		"东方卫视",
		"CCTV-1 综合",
		"内蒙古蒙语文化频道",
		"江苏公共·新闻频道", // 含间隔号，汉字仍在
	}
	for _, s := range yes {
		if !HasHan(s) {
			t.Errorf("HasHan(%q) = false, want true", s)
		}
	}
	// 这些**不是**「已可读」：纯拉丁/数字/符号、空串、全角标点与日文假名
	// （`CCTV-1 (720p)` 仍是英文名，必须继续算未译）。
	no := []string{
		"", "CCTV-1 (720p)", "Beijing Satellite TV", "CHC Home Theater",
		"（720p）", "CCTV-5+", "ハイビジョン", // 全角标点/假名不算汉字
	}
	for _, s := range no {
		if HasHan(s) {
			t.Errorf("HasHan(%q) = true, want false", s)
		}
	}
}
