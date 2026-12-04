package live

import (
	"regexp"
	"strings"
	"unicode"
)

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

	// ---- 2026-12-04 补齐：省市地面频道（逐个核对官方名，不走规则） ----
	// 这些**不能**用规则推：同名英文在不同台官方译法不同 ——
	// `JiangxiCityChannel` 是「江西都市频道」而 `JiangsuCityChannel` 是「江苏城市频道」；
	// `XxxMovieChannel` 一律是「影视频道」不是「电影频道」；
	// `XxxNewsChannel` 有「新闻频道」（湖南/楚雄/鹤壁）与「新闻综合频道」（萍乡/酒泉）两种。
	"ChuzhouNewsChannel.cn":                   "滁州新闻综合频道",
	"ChuzhouPublicChannel.cn":                 "滁州公共频道",
	"ChuzhouScienceEducationChannel.cn":       "滁州科教频道",
	"HunanNewsChannel.cn":                     "湖南新闻频道",
	"HunanPoliticsLawChannel.cn":              "湖南政法频道",
	"HunanWomensChannel.cn":                   "湖南女性频道",
	"PingxiangTVNewsChannel.cn":               "萍乡新闻综合频道",
	"JiuquanTVNewsComprehensiveChannel.cn":    "酒泉新闻综合频道",
	"JiangsuCityChannel.cn":                   "江苏城市频道",
	"JiangsuEducationalChannel.cn":            "江苏教育频道",
	"JiangsuMovieChannel.cn":                  "江苏影视频道",
	"JiangsuPublicNewsChannel.cn":             "江苏公共·新闻频道",
	"JiangsuSportsLeisureChannel.cn":          "江苏体育休闲频道",
	"JiangsuVarietyChannel.cn":                "江苏综艺频道",
	"ShandongTVAgriculturalScienceChannel.cn": "山东农科频道",
	"ShandongTVChildrensChannel.cn":           "山东少儿频道",
	"ShandongTVLifeChannel.cn":                "山东生活频道",
	"ShandongTVQiluChannel.cn":                "山东齐鲁频道",
	"ShandongTVSportsChannel.cn":              "山东体育频道",
	"ShandongTVVarietyChannel.cn":             "山东综艺频道",
	"SichuanTVWomenandChildrenChannel.cn":     "四川妇女儿童频道",
	"ZhejiangChildrensChannel.cn":             "浙江少儿频道",
	"ZhejiangEconomicChannel.cn":              "浙江经济频道",
	"ZhejiangEducationTechnologyChannel.cn":   "浙江教育科技频道",
	"ZhejiangMinshengLeisure.cn":              "浙江民生休闲频道",
	"XianBusinessInformationChannel.cn":       "西安商务资讯频道",
	"XianSilkRoadChannel.cn":                  "西安丝路频道",
	"XuzhouEconomicLifeChannel.cn":            "徐州经济生活频道",
	"DunhuangTV.cn":                           "敦煌电视台",
	"HezhengTV.cn":                            "和政电视台",
	"LiangshanTV.cn":                          "凉山电视台",
	"KangbaTV.cn":                             "康巴卫视",
	"HeilongjiangTV.cn":                       "黑龙江卫视",
	"LiaoningTV.cn":                           "辽宁卫视",
	"NeiMonggolTV2MongolianCultureChannel.cn": "内蒙古蒙语文化频道",

	// ---- 2026-12-04 补齐：品牌/付费频道（专名，无规则可言） ----
	"CETV1.cn":                        "中国教育电视台一套",
	"CETV2.cn":                        "中国教育电视台二套",
	"CCTVPlus1.cn":                    "CCTV+ 1",
	"CCTVPlus2.cn":                    "CCTV+ 2",
	"CCTV4K.cn":                       "CCTV-4K 超高清",
	"CHCAction.cn":                    "CHC 动作电影频道",
	"CHCHomeTheater.cn":               "CHC 家庭影院",
	"GoldenEagleCartoon.cn":           "金鹰卡通",
	"BRTVKakuChildrensChannel.cn":     "北京卡酷少儿",
	"YouManCartoonChannel.cn":         "优漫卡通",
	"DocumentaryHumanitiesChannel.cn": "纪实人文频道",
	"ChinaWeatherChannel.cn":          "中国气象频道",
	"FengshangShoppingChannel.cn":     "风尚购物频道",
	// CND = 中央新影集团（科影厂，cndfilm.com）。
	// 频道名由上游 url 拼音首字母硬证：FXZL=发现之旅、ZXS=中学生。
	"CNDFilmDiscoveryChannel.cn":    "发现之旅频道",
	"CNDFilmMiddleSchoolChannel.cn": "中学生频道",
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

// cnKeepLatin **有意**保留英文原名的频道，不计入「未译名」。
//
// 为什么需要这个清单：后台会按「没有中文名」筛出待补频道。境外台与查不到
// 官方中文名的台如果也算进去，运维会把它们当成漏译反复确认（现网 6 条，
// 每次看后台都要重新判一遍「这是不是忘了补」）。
//
// 两类：
//   - 境外台：其中文名不是官方定名，硬译只会更难核对（沿用「宁缺勿错」）；
//   - 暂无权威中文名：内置表与 iptv-org 的 alt_names 都没有，等待人工确认。
//
// 注意与 cnNamesByTvgID 的区别：这里**不进**映射表（否则会在直播页显示一个
// 我们自己编的中文名）；只是告诉后台「这条不用补」。
var cnKeepLatin = map[string]bool{
	// 境外中文/宗教台
	"ABNChina.us": true,
	"AndoTV.cn":   true,
	"AngelTV.in":  true,
	"BreadTV.cn":  true,
	"HomePlus.ir": true,
	// 暂无权威中文名（iptv-org 无 alt_names；上游 logo 为甘肃卫视台标但
	// 频道名与甘肃卫视对不上，待人工确认后再入表）。
	"HighChannelTV.cn": true,
}

// IsLatinKept 该 tvg-id 是否「有意保留英文原名」。
//
// 服务层用它把后台「未译名」计数限定在真正待补的频道上。
func IsLatinKept(tvgID string) bool {
	return cnKeepLatin[tvgIDBase(tvgID)]
}

// cnChannelQualityRe 从频道名里剔除的画质标记：`(1080p)` / `(576i)` / `(540p)` / `(406p)` …
//
// 用正则而不是枚举清单：iptv-org 给的是**实际分辨率**，现网就有 2160/1080/960/720/600/
// 576/540/480/406/404/400/180 十几种，而且上游随时会加新值。枚举清单漏一个就
// 会让匹配键带尾缀、整条映射失效（2026-12-04 就是这样漏了 (576p)/(540p)，
// 使 4 条卫视明明在词表里却匹配不上）。
var cnChannelQualityRe = regexp.MustCompile(`\(\d+[pi]\)`)

// cnChannelStatusRe 剔除状态标记：`[Not 24/7]`、`[Geo-blocked]` 之类。
// 中文台名本身不含方括号，吃掉整段不会误伤。
var cnChannelStatusRe = regexp.MustCompile(`\[[^\]]*\]`)

// cnChannelTailMarks 剔除 SD/HD 类尾巴（无括号形式，如 `Beijing Satellite TV HD`）。
// 长记号在前：` fhd` 必须先于 ` hd` 处理，否则会被拆成 ` f` 残留。
var cnChannelTailMarks = []string{" fhd", " uhd", " hd", " sd"}

// cnSatelliteRegions 卫星频道的地名白名单（小写英文 → 中文）。
//
// 只服务「{地名} Satellite TV/Channel → {地名}卫视」这一**语义确定**的模式：
// 有上星频道的台在中文里就叫「卫视」，不存在第二种译法。
//
// 为什么只做这一种模式、不做「XX TV」「XX City Channel」之类：
// 现网已映射表里 `GuizhouTV/HunanTV/JiangxiTV` 是「卫视」而 `SipingTV/TonghuaTV/GuangzhouTV`
// 是「电视台」；`JiangxiCityChannel` 是「江西都市频道」而 `JiangsuCityChannel` 是
// 「江苏城市频道」—— 同一英文在不同台的官方名不同，规则推必然错。详见方案文档 §0。
var cnSatelliteRegions = map[string]string{
	"beijing":  "北京",
	"bingtuan": "兵团",
	"jiangsu":  "江苏",
	"ningxia":  "宁夏",
	"shandong": "山东",
	"sichuan":  "四川",
	"yanbian":  "延边",
	"yunnan":   "云南",
	"zhejiang": "浙江",
}

// cnSatelliteSuffixes 卫星频道的两种英文写法（`Ningxia` 用的是 Channel 不是 TV）。
var cnSatelliteSuffixes = []string{" satellite tv", " satellite channel"}

// satelliteCnName 按模式推导卫星频道中文名；不匹配返回空串。
//
// 入参必须是 cleanChannelName 处理过的名字（小写、已剔除 (1080p)/[Geo-blocked]/HD 等）。
func satelliteCnName(clean string) string {
	for _, suf := range cnSatelliteSuffixes {
		if !strings.HasSuffix(clean, suf) {
			continue
		}
		if cn := cnSatelliteRegions[strings.TrimSuffix(clean, suf)]; cn != "" {
			return cn + "卫视"
		}
	}
	return ""
}

// HasHan 字符串里是否含汉字。
//
// 用途：判断「这个频道名已经不需要翻译」。上游并非只有 iptv-org 的英文名——
// 咪咕内置源的频道名本身就是中文（`CCTV1综合` / `东方卫视`），它们既没有 tvg-id
// 也不在内置表里。若只按「表命中 or 人工覆盖」判 mapped，后台会把 120 个中文频道
// 全列进「未译名」，运维每次都得重新确认一遍，等于发现机制自身在制造噪声。
//
// 只判 Han（不含全角标点/日文假名）：`CCTV-1 综合` 这类混排算已可读，
// 而 `CCTV-1 (720p)` 这种纯拉丁名仍然算未译。
func HasHan(s string) bool {
	for _, r := range s {
		if unicode.Is(unicode.Han, r) {
			return true
		}
	}
	return false
}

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
	s = cnChannelQualityRe.ReplaceAllString(s, "")
	s = cnChannelStatusRe.ReplaceAllString(s, "")
	for _, suf := range cnChannelTailMarks {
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
	clean := cleanChannelName(name)
	if s := cnNamesByCleanName[clean]; s != "" {
		return s
	}
	// 最后一道：只对语义确定的「XX Satellite TV/Channel」做组合推导。
	// 放在表之后 —— 表里显式写的条目永远优先（允许逐条纠正）。
	// 有意保留英文的频道（见 cnKeepLatin）这里返回空，调用方沿用原名。
	if IsLatinKept(tvgID) {
		return ""
	}
	return satelliteCnName(clean)
}
