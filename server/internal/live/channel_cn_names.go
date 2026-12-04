package live

import "strings"

// 中文频道名映射（2026-12-04 用户要求「iptv-org 批量做中文名称映射」）。
//
// 为什么在代码里放一份：iptv-org 的 cn.m3u 给的是英文名（`Anhui TV (1080p)`、
// `Dongguan Comprehensive News Channel`），而它的**播放地址会随上游源站变动**。
// 若只把中文名写进覆盖层（按 url 对齐），一旦上游换地址，映射就整体失效、
// 界面又变回英文。所以这里按 `tvg-id` 建表 —— id 是 iptv-org 自己的频道标识，
// 比 url 稳定得多；url 变了名字照样映射得上。
//
// 与覆盖层的关系：DB 的 live_channel_state.display_name 仍然**优先级最高**
// （用户/后台可以逐条改并立即生效）；本表只是「没有手工覆盖时的默认中文名」。
// 三层顺序：DB display_name > 本表 > 解析名。
//
// 映射原则（沿用项目「宁缺勿错」）：
//   - 有确定官方中文名的才映射（央视/卫视/省市台/央视频道）；
//   - 境外台与查不到中文名的（ABN China、Ando TV、Bread TV、HomePlus、
//     Angel TV Chinese）**故意不映射**，保留英文原名 —— 瞎译比英文更难核对。
//
// key 的形态：`tvg-id` 去掉 `@画质` 后缀（`CCTV1.cn@SD` → `CCTV1.cn`），
// 因为 iptv-org 会在频道升清晰度时把 @SD 改成 @HD，去掉后仍命中。
var cnNamesByTvgID = map[string]string{
	// ---- 央视频道（免费开路） ----
	"CCTV1.cn":     "CCTV-1 综合",
	"CCTV2.cn":     "CCTV-2 财经",
	"CCTV3.cn":     "CCTV-3 综艺",
	"CCTV4.cn":     "CCTV-4 中文国际",
	"CCTV5.cn":     "CCTV-5 体育",
	"CCTV5Plus.cn": "CCTV-5+ 体育赛事",
	"CCTV6.cn":     "CCTV-6 电影",
	"CCTV7.cn":     "CCTV-7 国防军事",
	"CCTV8.cn":     "CCTV-8 电视剧",
	"CCTV8K.cn":    "CCTV-8K 超高清",
	"CCTV9.cn":     "CCTV-9 纪录",
	"CCTV10.cn":    "CCTV-10 科教",
	"CCTV11.cn":    "CCTV-11 戏曲",
	"CCTV12.cn":    "CCTV-12 社会与法",
	"CCTV13.cn":    "CCTV-13 新闻",
	"CCTV14.cn":    "CCTV-14 少儿",
	"CCTV15.cn":    "CCTV-15 音乐",
	"CCTV16.cn":    "CCTV-16 奥林匹克",
	"CCTV17.cn":    "CCTV-17 农业农村",

	// ---- 央视旗下付费频道（中央数字电视传媒，官方名） ----
	"CCTVBilliards.cn":        "CCTV-台球",
	"CCTVCultureofQuality.cn": "CCTV-文化精品",
	"CCTVGolfTennis.cn":       "CCTV-高尔夫网球",
	"CCTVHealth.cn":           "CCTV-卫生健康",
	"CCTVNostalgiaTheater.cn": "CCTV-怀旧剧场",
	"CCTVStormFootball.cn":    "CCTV-风云足球",
	"CCTVStormMusic.cn":       "CCTV-风云音乐",
	"CCTVStormTheater.cn":     "CCTV-风云剧场",
	"CCTVTheFirstTheater.cn":  "CCTV-第一剧场",
	"CCTVWeaponTechnology.cn": "CCTV-兵器科技",
	"CCTVWomensFashion.cn":    "CCTV-女性时尚",
	"CCTVWorldGeography.cn":   "CCTV-世界地理",

	// ---- 省级卫视 ----
	"AnhuiTV.cn":              "安徽卫视",
	"GuangdongSatelliteTV.cn": "广东卫视",
	"HebeiTV.cn":              "河北卫视",
	"HunanTV.cn":              "湖南卫视",
	"JiangxiTV.cn":            "江西卫视",
	"GuizhouTV.cn":            "贵州卫视",
	"QinghaiTV.cn":            "青海卫视",
	"ShandongTV.cn":           "山东卫视",
	"TianjinTV.cn":            "天津卫视",
	"NeiMonggolTV.cn":         "内蒙古卫视",
	"ShenzhenSatelliteTV.cn":  "深圳卫视",
	"XizangTVChinese.cn":      "西藏卫视",
	"XizangTVTibetan.cn":      "西藏藏语卫视",

	// ---- 省级/城市台地面频道 ----
	"AnshunComprehensiveNewsChannel.cn":    "安顺新闻综合频道",
	"BaichengTV.cn":                        "白城电视台",
	"ChaozhouPublicChannel.cn":             "潮州公共频道",
	"ChifengComprehensiveNewsChanel.cn":    "赤峰新闻综合频道",
	"ChuxiongNewsChannel.cn":               "楚雄新闻频道",
	"DongguanComprehensiveNewsChannel.cn":  "东莞新闻综合频道",
	"DragonTVInternational.cn":             "东方卫视国际",
	"FujianComprehensiveChannel.cn":        "福建综合频道",
	"GuangzhouTV.cn":                       "广州电视台",
	"HarbinComprehensiveNewsChannel.cn":    "哈尔滨新闻综合频道",
	"HarbinMovieChannel.cn":                "哈尔滨影视频道",
	"HebiNewsChannel.cn":                   "鹤壁新闻频道",
	"HunanEconomyChannel.cn":               "湖南经视频道",
	"JiangxiChildrensChannel.cn":           "江西少儿频道",
	"JiangxiCityChannel.cn":                "江西都市频道",
	"JiangxiEconomyLifeChannel.cn":         "江西经济生活频道",
	"JiangxiMovieChannel.cn":               "江西影视频道",
	"JiangxiPublicAgricultureChannel.cn":   "江西公共农业频道",
	"JilinCityChannel.cn":                  "吉林市频道",
	"JilinLifestyleChannel.cn":             "吉林生活频道",
	"JilinMovieChannel.cn":                 "吉林影视频道",
	"JilinRuralChannel.cn":                 "吉林乡村频道",
	"JingmenComprehensiveNewsChannel.cn":   "荆门新闻综合频道",
	"LanzhouComprehensiveNewsChannel.cn":   "兰州新闻综合频道",
	"LanzhouCultureTourismChannel.cn":      "兰州文旅频道",
	"NanchangNewsGeneralistChannel.cn":     "南昌新闻综合频道",
	"ShuozhouNewsComprehensiveChannel.cn":  "朔州新闻综合频道",
	"SipingTV.cn":                          "四平电视台",
	"YanbianCineseComprehensiveChannel.cn": "延边汉语综合频道",
	"YichangSanxiaGeneralChannel.cn":       "宜昌三峡综合频道",
	"YichangSanxiaTravelLifeChannel.cn":    "宜昌三峡旅游生活频道",
	"ZhejiangInternationalChannel.cn":      "浙江国际频道",
	"QianjiangChannel.cn":                  "黔江频道",
	"TonghuaTV.cn":                         "通化电视台",
	"GuangxiVarietyTravelChannel.cn":       "广西综艺旅游频道",

	// ---- 新疆/青岛成套频道 ----
	"XinjiangTV2.cn": "新疆电视台 2 套",
	"XinjiangTV3.cn": "新疆电视台 3 套",
	"XinjiangTV8.cn": "新疆电视台 8 套",
	"XinjiangTV1.cn": "新疆电视台 1 套",
	"QTV1.cn":        "青岛电视台 1 套",
	"QTV2.cn":        "青岛电视台 2 套",
	"QTV3.cn":        "青岛电视台 3 套",
	"QTV4.cn":        "青岛电视台 4 套",
	"QTV5.cn":        "青岛电视台 5 套",
	"QTV6.cn":        "青岛电视台 6 套",

	// ---- 境外中文频道（有确定中文名） ----
	"TVBRICSChinese.cn": "金砖电视台（中文）",
	"VoATVChina.cn":     "美国之音中文电视",
}

// cnNamesByCleanName 按「去掉画质/状态标记后的小写名」兜底的映射。
//
// 只在 tvg-id 缺失或 iptv-org 改了 id 时才用得上；与上表内容一致，
// 故意另立一份而不是运行时反查 —— 两份都能一眼核对，出错容易发现。
var cnNamesByCleanName = map[string]string{
	"cctv-1":  "CCTV-1 综合",
	"cctv-2":  "CCTV-2 财经",
	"cctv-3":  "CCTV-3 综艺",
	"cctv-4":  "CCTV-4 中文国际",
	"cctv-5":  "CCTV-5 体育",
	"cctv-5+": "CCTV-5+ 体育赛事",
	"cctv-6":  "CCTV-6 电影",
	"cctv-7":  "CCTV-7 国防军事",
	"cctv-8":  "CCTV-8 电视剧",
	"cctv-8k": "CCTV-8K 超高清",
	"cctv-9":  "CCTV-9 纪录",
	"cctv-10": "CCTV-10 科教",
	"cctv-11": "CCTV-11 戏曲",
	"cctv-12": "CCTV-12 社会与法",
	"cctv-13": "CCTV-13 新闻",
	"cctv-14": "CCTV-14 少儿",
	"cctv-15": "CCTV-15 音乐",
	"cctv-16": "CCTV-16 奥林匹克",
	"cctv-17": "CCTV-17 农业农村",

	"anhui tv":                          "安徽卫视",
	"guangdong satellite tv":            "广东卫视",
	"hebei tv":                          "河北卫视",
	"hunan tv":                          "湖南卫视",
	"jiangxi tv":                        "江西卫视",
	"guizhou tv":                        "贵州卫视",
	"qinghai tv":                        "青海卫视",
	"qianjiang channel":                 "黔江频道",
	"shandong tv":                       "山东卫视",
	"tianjin tv":                        "天津卫视",
	"xinjiang tv 1":                     "新疆电视台 1 套",
	"tonghua tv":                        "通化电视台",
	"nei monggol tv":                    "内蒙古卫视",
	"shenzhen satellite tv":             "深圳卫视",
	"xizang tv chinese":                 "西藏卫视",
	"xizang tv tibetan":                 "西藏藏语卫视",
	"dragon tv international":           "东方卫视国际",
	"fujian comprehensive channel":      "福建综合频道",
	"guangzhou tv":                      "广州电视台",
	"harbin movie channel":              "哈尔滨影视频道",
	"hunan economy channel":             "湖南经视频道",
	"jiangxi children's channel":        "江西少儿频道",
	"jiangxi city channel":              "江西都市频道",
	"jiangxi movie channel":             "江西影视频道",
	"jilin city channel":                "吉林市频道",
	"jilin lifestyle channel":           "吉林生活频道",
	"jilin movie channel":               "吉林影视频道",
	"jilin rural channel":               "吉林乡村频道",
	"lanzhou culture & tourism channel": "兰州文旅频道",
	"qingdao tv 1":                      "青岛电视台 1 套",
	"qingdao tv 2":                      "青岛电视台 2 套",
	"qingdao tv 3":                      "青岛电视台 3 套",
	"qingdao tv 4":                      "青岛电视台 4 套",
	"qingdao tv 5":                      "青岛电视台 5 套",
	"qingdao tv 6":                      "青岛电视台 6 套",
	"qtv-1":                             "青岛电视台 1 套",
	"qtv-2":                             "青岛电视台 2 套",
	"qtv-3":                             "青岛电视台 3 套",
	"qtv-4":                             "青岛电视台 4 套",
	"qtv-5":                             "青岛电视台 5 套",
	"qtv-6":                             "青岛电视台 6 套",
	"tv brics chinese":                  "金砖电视台（中文）",
	"voa tv china":                      "美国之音中文电视",
}

// cnChannelQualitySuffixes 从频道名里剔除的画质/状态标记。
//
// iptv-org 把这些信息塞在名字里（`(720p)`、` HD`、`[Geo-blocked]`、`[Not 24/7]`），
// 换成中文名后它们既冗余（OSD 已显示分辨率）又难读，所以只在**匹配键**里剔掉，
// 不改动解析出的原始 Name —— 原始名仍随 API 返回，便于排障对账。
var cnChannelQualitySuffixes = []string{
	"(2160p)", "(1080p)", "(960p)", "(720p)", "(600p)", "(576i)", "(480p)",
	"[geo-blocked]", "[not 24/7]", " hd", " sd", " fhd", " uhd",
}

// tvgIDBase 取 tvg-id 的稳定部分：`CCTV1.cn@SD` → `CCTV1.cn`（去掉 @画质）。
func tvgIDBase(tvgID string) string {
	s := strings.TrimSpace(tvgID)
	if i := strings.IndexByte(s, '@'); i >= 0 {
		s = s[:i]
	}
	return s
}

// cleanChannelName 归一化频道名用于兜底匹配：小写、去画质/状态标记、压空白。
func cleanChannelName(name string) string {
	s := strings.ToLower(strings.TrimSpace(name))
	for _, suf := range cnChannelQualitySuffixes {
		s = strings.ReplaceAll(s, suf, "")
	}
	return strings.Join(strings.Fields(s), " ")
}

// CNNameFor 返回内置中文名；没有映射返回空串。
//
// 调用方（服务层）拿到空串时就沿用解析名 —— 不在这里编一个「中文音译」，
// 因为查不到官方名的台（境外台）译错比留英文更难核对。
func CNNameFor(tvgID, name string) string {
	if s := cnNamesByTvgID[tvgIDBase(tvgID)]; s != "" {
		return s
	}
	if s := cnNamesByCleanName[cleanChannelName(name)]; s != "" {
		return s
	}
	return ""
}
