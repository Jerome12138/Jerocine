package live

import (
	"encoding/xml"
	"io"
	"sort"
	"strings"
	"time"
)

// EPGProgramme 一条节目（XMLTV <programme>）。
//
// 时间统一为 **epoch 毫秒（Instant）**：解析阶段就把 "20261203180000 +0800"
// 归一成绝对时间，比较/排序/筛选全用绝对时间，只有展示层才按时区格式化。
// 这样避免「把带偏移的时间当本地时间解析」「二次 ±8 偏移」「按 UTC 筛选却按本地展示」
// 三类错天错节目问题。
type EPGProgramme struct {
	ChannelID string `json:"channelId"`
	StartMs   int64  `json:"startMs"`
	StopMs    int64  `json:"stopMs"`
	Title     string `json:"title"`
	Desc      string `json:"desc"`
}

// EPG 一个 XMLTV 文档的解析结果。
type EPG struct {
	// ByChannel channelID → 按 StartMs 升序的节目列表。
	ByChannel map[string][]EPGProgramme
	// DisplayNames channelID → display-name（用于多级匹配兜底）。
	DisplayNames map[string]string
}

// xmltvTimeLayout XMLTV 时间格式："20261203180000 +0800"。
// 注意 Go 的时区占位是连写的 "-0700"（无空格），与 XMLTV 的空格分隔需先合并。
const xmltvTimeLayout = "20060102150405 -0700"

// parseXMLTVTime 把 XMLTV 时间串解析为 epoch 毫秒。
//
// 兼容三种写法：
//   - "20261203180000 +0800"（标准，偏移可正可负）
//   - "20261203180000"（无偏移：按 UTC 解释，不猜本地时区 —— 不确定就不偏移）
//   - "2026-12-03 18:00:00 +0800"（部分源用横杠格式）
func parseXMLTVTime(s string) (int64, bool) {
	s = strings.TrimSpace(s)
	if s == "" {
		return 0, false
	}
	// 横杠格式归一："2026-12-03 18:00:00 +0800" → "20261203180000 +0800"
	if strings.Contains(s, "-") {
		parts := strings.Fields(s)
		if len(parts) >= 2 && len(parts[0]) == 10 && len(parts[1]) >= 8 {
			d := strings.ReplaceAll(parts[0], "-", "")           // 20261203
			tm := strings.ReplaceAll(parts[1][:8], ":", "")      // 180000
			if len(d) == 8 && len(tm) == 6 {
				s = d + tm
				if len(parts) >= 3 {
					s += " " + parts[2]
				}
			}
		}
	}

	if len(s) == 14 { // 纯 14 位，无偏移
		t, err := time.ParseInLocation("20060102150405", s, time.UTC)
		if err != nil {
			return 0, false
		}
		return t.UnixMilli(), true
	}

	// 偏移与时间之间可能是 1 个或多个空格
	if i := strings.IndexByte(s, ' '); i > 0 {
		s = s[:i] + " " + strings.TrimSpace(s[i:])
	}
	t, err := time.Parse(xmltvTimeLayout, s)
	if err != nil {
		return 0, false
	}
	return t.UnixMilli(), true
}

// xmlTVRoot 流式解析用的最小结构（只取需要的字段，忽略 icon/desc 之外的扩展）。
type xmlTVRoot struct {
	XMLName   xml.Name     `xml:"tv"`
	Channels  []xmlChannel `xml:"channel"`
	Programme []xmlProg    `xml:"programme"`
}

type xmlChannel struct {
	ID          string   `xml:"id,attr"`
	DisplayName []string `xml:"display-name"`
}

type xmlProg struct {
	Start   string   `xml:"start,attr"`
	Stop    string   `xml:"stop,attr"`
	Channel string   `xml:"channel,attr"`
	Title   []string `xml:"title"`
	Desc    []string `xml:"desc"`
}

// ParseXMLTV 解析 XMLTV 文本。
//
// 解析失败的**单条节目直接跳过**（宁缺勿错：坏时间/坏频道不猜），
// 整体解析错误才返回 error。空文档返回非 nil 的空 EPG，便于调用方统一处理。
func ParseXMLTV(r io.Reader) (*EPG, error) {
	var root xmlTVRoot
	dec := xml.NewDecoder(r)
	// 部分源带非 UTF-8 声明或未声明编码，交给 Go 按 UTF-8 读；容错交给调用方
	if err := dec.Decode(&root); err != nil {
		return nil, err
	}

	epg := &EPG{
		ByChannel:    make(map[string][]EPGProgramme),
		DisplayNames: make(map[string]string),
	}
	for _, ch := range root.Channels {
		if ch.ID == "" {
			continue
		}
		if len(ch.DisplayName) > 0 {
			epg.DisplayNames[ch.ID] = strings.TrimSpace(ch.DisplayName[0])
		}
	}
	for _, p := range root.Programme {
		if p.Channel == "" {
			continue
		}
		start, ok := parseXMLTVTime(p.Start)
		if !ok {
			continue
		}
		stop, ok := parseXMLTVTime(p.Stop)
		if !ok || stop <= start {
			// stop 缺失/倒挂：按 +30min 兜底会让「当前节目」判断失真，直接丢弃
			continue
		}
		title := ""
		if len(p.Title) > 0 {
			title = strings.TrimSpace(p.Title[0])
		}
		if title == "" {
			continue
		}
		desc := ""
		if len(p.Desc) > 0 {
			desc = strings.TrimSpace(p.Desc[0])
		}
		epg.ByChannel[p.Channel] = append(epg.ByChannel[p.Channel], EPGProgramme{
			ChannelID: p.Channel,
			StartMs:   start,
			StopMs:    stop,
			Title:     title,
			Desc:      desc,
		})
	}
	for id := range epg.ByChannel {
		list := epg.ByChannel[id]
		sort.Slice(list, func(i, j int) bool { return list[i].StartMs < list[j].StartMs })
		epg.ByChannel[id] = list
	}
	return epg, nil
}

// normName 频道名归一化：去空格/横杠/下划线，转小写，去常见后缀词。
// 仅用于**兜底匹配**，宁可比不上也不要错配。
func normName(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	repl := []string{" ", "-", "_", "·", "・", "　"}
	for _, r := range repl {
		s = strings.ReplaceAll(s, r, "")
	}
	for _, suffix := range []string{"高清", "标清", "超清", "蓝光", "hd", "fhd", "uhd", "sd"} {
		s = strings.TrimSuffix(s, suffix)
	}
	return s
}

// MatchChannelID 多级频道匹配（借鉴 tivimini，按可靠性降序）。
//
//	① tvg-id == channel/@id          —— 最可靠，直接命中
//	② tvg-name 精确命中 display-name —— 名字完全一致
//	③ 归一化名称匹配                 —— 去空格/横杠/常见画质后缀后一致
//
// 全不命中返回 ""（宁缺勿错：不猜、不模糊包含匹配）。
func (e *EPG) MatchChannelID(tvgID, tvgName, channelName string) string {
	if e == nil {
		return ""
	}
	if id := strings.TrimSpace(tvgID); id != "" {
		if _, ok := e.ByChannel[id]; ok {
			return id
		}
		if _, ok := e.DisplayNames[id]; ok {
			return id
		}
	}
	name := strings.TrimSpace(tvgName)
	if name == "" {
		name = strings.TrimSpace(channelName)
	}
	if name != "" {
		if id := e.firstMatchingDisplayName(func(dn string) bool {
			return strings.EqualFold(strings.TrimSpace(dn), name)
		}); id != "" {
			return id
		}
	}
	if n := normName(name); n != "" {
		if id := e.firstMatchingDisplayName(func(dn string) bool {
			return normName(dn) == n
		}); id != "" {
			return id
		}
	}
	return ""
}

// firstMatchingDisplayName 返回所有命中 display-name 的频道里 **id 字典序最小** 的那个。
//
// 为什么不能直接 `for id := range map { return id }`：Go 的 map 遍历顺序是随机的。
// 同名台在多份 EPG 里可能是不同 id（"CCTV1" 与 "CCTV-1" 归一化后相同），不固定就会
// 出现「同一频道在两次请求间命中不同 EPG 频道」——节目单来回跳，用户看到的是乱序。
// 取最小 id 是确定性的，代价仍是 O(n)，与原来一样。
func (e *EPG) firstMatchingDisplayName(match func(string) bool) string {
	best := ""
	for id, dn := range e.DisplayNames {
		if !match(dn) {
			continue
		}
		if best == "" || id < best {
			best = id
		}
	}
	return best
}

// Now 当前节目：StartMs <= now < StopMs（overlap 语义，跨天节目也能正确命中）。
//
// 列表已按 start 排序，用二分定位后线性回看少量重叠项（同时段多节目极少）。
func (e *EPG) Now(channelID string, nowMs int64) (EPGProgramme, bool) {
	list := e.programmes(channelID)
	if len(list) == 0 {
		return EPGProgramme{}, false
	}
	// 找第一个 start > now 的位置，它前一条就是**候选**当前节目。
	idx := sort.Search(len(list), func(i int) bool { return list[i].StartMs > nowMs })
	if idx == 0 {
		return EPGProgramme{}, false // now 早于全部节目
	}
	// 先看紧邻的前一条 —— 正常（节目不重叠）情况下就是答案，O(log n)。
	if p := list[idx-1]; nowMs < p.StopMs {
		return p, true
	}
	// 没命中说明数据存在重叠（同一频道两条节目时间交叠，上游脏数据常见）。
	// 往前扫一个**有上限**的窗口：
	//   旧实现固定回看 8 条 —— 一档 3 小时长节目后接一堆 5 分钟短节目时，
	//   那档长节目会落在 8 条窗口外，被误判成「当前无节目」（整晚节目单空白）。
	// 上限取 64：足够跨过长节目后的短节目群，又不会为畸形数据退化成 O(n)。
	const maxLookback = 64
	for i := idx - 2; i >= 0 && i >= idx-1-maxLookback; i-- {
		if p := list[i]; p.StartMs <= nowMs && nowMs < p.StopMs {
			return p, true
		}
	}
	return EPGProgramme{}, false
}

// Next 下一个节目：start > now 的第一条。没有则 false。
func (e *EPG) Next(channelID string, nowMs int64) (EPGProgramme, bool) {
	list := e.programmes(channelID)
	if len(list) == 0 {
		return EPGProgramme{}, false
	}
	idx := sort.Search(len(list), func(i int) bool { return list[i].StartMs > nowMs })
	if idx >= len(list) {
		return EPGProgramme{}, false
	}
	return list[idx], true
}

func (e *EPG) programmes(channelID string) []EPGProgramme {
	if e == nil || channelID == "" {
		return nil
	}
	return e.ByChannel[channelID]
}

// ProgrammesFrom 返回「正在播或尚未开始」的最多 limit 条节目（输入须按 start 升序）。
//
// 为什么在**请求时**裁剪而不是缓存时：缓存存「今天+明天」的完整节目集，请求时按当前
// 时刻算窗口，才不会把刷新那一刻的窗口固化下来（那会让「正在播」随时间推移失真）。
//
// 边界：now 早于全部节目 → 取最前 limit 条；now 晚于全部节目 → 返回空（无当前/未来节目）。
func ProgrammesFrom(programmes []EPGProgramme, nowMs int64, limit int) []EPGProgramme {
	if len(programmes) == 0 || limit <= 0 {
		return nil
	}
	start := 0
	for start < len(programmes) && programmes[start].StopMs <= nowMs {
		start++
	}
	if start >= len(programmes) {
		return nil
	}
	end := start + limit
	if end > len(programmes) {
		end = len(programmes)
	}
	return programmes[start:end]
}
