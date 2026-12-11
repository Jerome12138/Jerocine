package domain

import (
	"fmt"
	"hash/fnv"
	"regexp"
)

// 多站点播放源匹配: 把片名/dbId 归一化后做 fnv32a, 作为 movie_play_source.match_key,
// 提高各站点间同一影片的匹配度。
var (
	// 空白字符(半角/全角/制表)一律丢弃: 源站片名的空格写法极不统一。
	reHashSpace = regexp.MustCompile(`\s|\x{3000}`)
	// 尾部"～别名～": 源站常用它挂副标题。
	reHashAlias = regexp.MustCompile(`～.*～$`)
	// 首尾标点/括号: 半角标点 + 中文常用成对符号。
	reHashPunct = regexp.MustCompile(`^[\s[:punct:]【】《》「」『』〔〕（）［］｛｝、，。；：·…—]+|[\s[:punct:]【】《》「」『』〔〕（）［］｛｝、，。；：·…—]+$`)
	// 季后缀截断: 只截「第N季」之后的尾巴(如 "僵尸道长第1季粤语" → "僵尸道长第1季"),
	// 保留季数这个分季区分位。
	//
	// ⚠ 2026-12-11 修正：原实现是 `季.*`（**任意**「季」都截断），把「季节与城堡」
	// 截成「季」、「雨季来临」截成「雨季」、「四季商人」截成「四季」，进而让
	// 完全不同的影片算出同一个 match_key（线上实测路径见 Harness
	// docs/03-采集与任务中心/方案-影片名称归一化草案-2026-12-11.md）。
	// 全量实测：168,283 部影片里 544 部的归一结果会变，958 组同键多 mid 中 46 组是
	// 这类误截断造成的（修后消失）。
	//
	// 刻意**不**截「最终季」之后的尾巴：「进击的巨人 最终季 Part.2」与
	// 「最终季完结篇前篇/后篇」是三部不同作品，截断会把它们合成一个键。
	reHashSeason = regexp.MustCompile(`(第[0-9零一二三四五六七八九十百]+季).*`)

	// 序号数字归一：把「第1季 / 第2部」的阿拉伯序号转成中文（→「第一季 / 第二部」）。
	//
	// 为什么需要（2026-12-11）：库内同一部剧存在两种写法 —— 「现在就出发第4季」（284 部）
	// 与「现在就出发第四季」（11,680 部）。两种写法算出两个 match_key，于是**一边写阿拉伯
	// 一边写中文时挂不上线**，跨源匹配直接失灵。
	//
	// **规范形态为什么选中文**（按各源 source_name 全量实测）：
	// 中文序号 40,627 条 vs 阿拉伯 678 条（98.4% 中文），14 个站点无一例外以中文为主。
	// 两个方向的收敛效果相同（归一后「同键多 mid」974 vs 973，差 1 组是「第0季」边角），
	// 但**迁移成本差 15 倍**：中→阿要改 12,440 部影片的 match_key，阿→中只需改 842 部。
	// 选多数派当规范，将来新增源大多不用改键。详见 Harness
	// docs/03-采集与任务中心/方案-影片名称归一化草案-2026-12-11.md §14。
	//
	// 只做「季 / 部」，**刻意不碰「期 / 集 / 话 / 回」**：
	//   - 期在动画里是季级（第2期）、在综艺里是集级（第20261210期），无法用一个规则判别；
	//   - 集/话/回 已被 reHashNoise 按「集数标记」剔除（且只认阿拉伯，故转换它们会
	//     改变剔除行为）；跨越这两套规则的边界不值得，收益也接近零（第N期仅 8 部）。
	reSeasonNum = regexp.MustCompile(`第\s*(\d+)\s*([季部])`)
)

// reHashNoise 片名噪声词 —— 采集源普遍把发行标记直接拼进片名, 这些标记与"作品本体"无关,
// 却让同一部片在不同源上算出不同的 match_key, 于是聚合时挂不上线。
// 归一化阶段整体剔除, 使"某某 1080P 中字"与"某某"落到同一个 key。
//
// 刻意**不含**"第N季"/"季": 季是分季区分位, 由 reHashSeason 单独收敛。
// 若把"第N季"当噪声删掉, "某某第一季"与"某某第二季"会被合并成同一部片。
var reHashNoise = regexp.MustCompile(`(?i)` +
	// 发布组标记: 整段方括号(半角/全角)含这些词则连括号一并剔除
	`\[[^\]]*(?:字幕组|字幕社|汉化|压制|发布组|资源组)[^\]]*\]|` +
	`【[^】]*(?:字幕组|字幕社|汉化|压制|发布组|资源组)[^】]*】|` +
	// 集数标记(不动"季")
	`第\s*\d+\s*[话話集期回]|` +
	`\b[Ss]\d{1,2}(?:[Ee]\d{1,3})?\b|` +
	`\b[Ee][Pp]?\s*\d{1,3}\b|` +
	`\b\d{1,2}x\d{1,3}\b|` +
	// 分辨率 / 画质 / 编码 / 封装 / 体积。
	// 分辨率组(1080P/4K)刻意**两侧都不锚定边界**: 源站几乎总把它与画质/编码连写(如 "4KHDR"、
	// "1080Px265"), 一加边界就整段漏剔; 数字+P/数字+K 的组合在片名里没有别的含义。
	// 其余标记保留 \b: 它们短(HD/BD/AVI...), 不锚定会误伤英文词(如 Aviation 被剔成 ation)。
	`(?:2160|1440|1080|720|480)[Pp]|` +
	`[48][Kk]|` +
	`\b(?:REMUX|BluRay|Blu-ray|BDRip|BRRip|BDMV|WEB-?DL|WEBRip|DVDRip|HDTV|FHD|UHD|HDR|SDR|HD|BD)\b|` +
	`\b(?:HEVC|AVC|AV1|x264|x265|H\.?264|H\.?265|10bit|8bit)\b|` +
	`\b(?:TrueHD|DDP|AAC|AC3|DTS)\b|` +
	`\b(?:MP4|MKV|AVI|RMVB|FLV)\b|` +
	// 体积: 左边界不锚定(常紧跟封装标记, 如 "MKV2.5GB", 锚了就锚不到)
	`\d+(?:\.\d+)?[GgMm][Bb]\b|` +
	// 字幕 / 语言包装
	`(?:国语中字|中英双字|双语字幕|中文字幕|简繁字幕|简体|繁体|中字|无字|生肉|熟肉)|` +
	// 更新进度
	`(?:更新至\d+[话話集]?|全集|合集|连载)`,
)

// reSeasonToken 季数标记（供 SplitSeason 用；须与 reHashSeason 的字符类保持一致）。
var reSeasonToken = regexp.MustCompile(`第[0-9零一二三四五六七八九十百]+季`)

// SplitSeason 把片名拆成「季数之外的主体」与「季数标记」；没有季数标记则第二返回值为空。
//
// 用途：跨源核对时处理「一侧不带季、一侧带季」的情形 —— 豆瓣条目常是**不分季的整体名**
// 而源站条目带「第N季」。调用方必须先确认**至多一侧**带季数才允许按主体比较：
// 两侧都带季（第一季 vs 第二季）说明是不同季，比了就是错配。
//
// 为什么不在 NormalizeName 里做：那里是 match_key 的口径，把季数整个删掉会让
// 「第1季」与「第2季」同键 —— 季是区分位，必须保留（见 reHashNoise 注释）。
func SplitSeason(name string) (base, season string) {
	if m := reSeasonToken.FindString(name); m != "" {
		return reSeasonToken.ReplaceAllString(name, ""), m
	}
	return name, ""
}

// arabicToCn 阿拉伯数字（1-999）转中文数字串；非数字或超范围返回空串（调用方原样保留）。
//
// 为什么上限 999：季数/部数不会更大。0 也返回空串 —— 「第0季」这种写法罕见且无意义，
// 原样保留比转成「第零季」更保守（宁缺勿错）。
func arabicToCn(s string) string {
	if s == "" {
		return ""
	}
	n := 0
	for _, r := range s {
		if r < '0' || r > '9' {
			return ""
		}
		n = n*10 + int(r-'0')
		if n > 999 {
			return ""
		}
	}
	d := [...]string{"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"}
	switch {
	case n <= 0:
		return ""
	case n < 10:
		return d[n]
	case n < 20:
		if n == 10 {
			return "十"
		}
		return "十" + d[n%10]
	case n < 100:
		out := d[n/10] + "十"
		if r := n % 10; r > 0 {
			out += d[r]
		}
		return out
	default:
		out := d[n/100] + "百"
		rem := n % 100
		switch {
		case rem == 0:
			return out
		case rem < 10:
			return out + "零" + d[rem]
		case rem < 20:
			out += "一十"
			if r := rem % 10; r > 0 {
				out += d[r]
			}
			return out
		default:
			out += d[rem/10] + "十"
			if r := rem % 10; r > 0 {
				out += d[r]
			}
			return out
		}
	}
}

// normalizeSeasonNum 把「第N季 / 第N部」的阿拉伯序号转成中文；解析不了就原样返回。
func normalizeSeasonNum(name string) string {
	return reSeasonNum.ReplaceAllStringFunc(name, func(m string) string {
		sub := reSeasonNum.FindStringSubmatch(m)
		if len(sub) < 3 {
			return m
		}
		if cn := arabicToCn(sub[1]); cn != "" {
			return "第" + cn + sub[2]
		}
		return m
	})
}

// NormalizeName 片名归一化: 去空白/尾部别名 → 剔噪声词 → 去首尾标点 → 序号转中文 → 季后缀截断。
// 即匹配键的归一化部分, 不含哈希。按片名采集时用它作为上游 wd 搜索关键字,
// 保证"搜索口径"与"匹配口径"一致。
func NormalizeName(name string) string {
	name = reHashSpace.ReplaceAllString(name, "")
	name = reHashAlias.ReplaceAllString(name, "")
	name = stripNoise(name)
	name = reHashPunct.ReplaceAllString(name, "")
	name = normalizeSeasonNum(name)
	name = reHashSeason.ReplaceAllString(name, "$1")
	return name
}

// SearchKeyword 归一化后**保留上游原文的序号写法**，只用于「向上游发起搜索」的关键字。
//
// 为什么不能用 NormalizeName：它的序号归一（阿→中）是为「键收敛」服务的，
// 而搜索要的是「在那个站上搜得到」。某个站把该片写作「第4季」，拿「第四季」去搜
// 就搜不到 —— 搜索词必须贴着上游原文。所以：匹配键用 NormalizeName（已收敛），
// 搜索词用本函数（不动序号写法）。
//
// 精确过滤（spider_service.pickExactHits）两侧都用 NormalizeName，
// 所以中文/阿拉伯写法不会因此对不上。
func SearchKeyword(name string) string {
	name = reHashSpace.ReplaceAllString(name, "")
	name = reHashAlias.ReplaceAllString(name, "")
	name = stripNoise(name)
	name = reHashPunct.ReplaceAllString(name, "")
	name = reHashSeason.ReplaceAllString(name, "$1")
	return name
}

// stripNoise 反复剔除噪声词直到不再变化。
// 迭代而非单趟的原因: 源站常把多个标记连写(如 "1080Px265"), 第一趟剔掉 "1080P" 之后,
// "x265" 前面才空出可锚定的边界, 需要再跑一趟才能剔净。上限 4 趟(每趟必缩短串, 不会不收敛)。
func stripNoise(name string) string {
	for i := 0; i < 4; i++ {
		next := reHashNoise.ReplaceAllString(name, "")
		if next == name {
			break
		}
		name = next
	}
	return name
}

// GenerateHashKey 归一化 key(去空白/噪声词/首尾标点/季后缀)后取 fnv32a 十进制串。
func GenerateHashKey[K string | ~int | int64](key K) string {
	name := NormalizeName(fmt.Sprint(key))
	h := fnv.New32a()
	_, _ = h.Write([]byte(name))
	return fmt.Sprint(h.Sum32())
}
