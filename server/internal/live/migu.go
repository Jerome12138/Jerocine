package live

import (
	"encoding/json"
	"fmt"
	"net/url"
	"sort"
	"strings"
)

// 咪咕直播频道树（FLV 阶段 1）。
//
// 上游形状（2026-12-03 实测）：
//
//	GET https://program-sc.miguvideo.com/live/v2/tv-data/{vomsID}
//	{"code":200,"body":{
//	   "liveList":[{"name":"央视","vomsID":"a5f7..."}],      // 分类
//	   "dataList":[{"name":"CCTV1综合","pID":"608807420","pics":{...},"now":{...}}], // 该分类下的频道
//	   "nowVomsId":"a5f7..."}}
//
// 根 vomsID 只回「分类清单 + 当前分类频道」，要拿全量必须按 liveList 逐个 vomsID 再拉一次。
const (
	// MiguDefaultVomsID 频道树入口（稳定分类节点「卫视」）。源 url 为空时用它。
	//
	// ⚠️ 2026-12-03 实测纠正：老入口 `a5f78af9…`（原「央视」节点）已被咪咕**冻结成占位**，
	// 只回 `liveList=[央视]` + `dataList=[CCTV3综艺 pID=111111]`、`dataVersion` 停在 2025-11
	// ——把它当入口只会拿到 1 个假频道，被退化守卫拦下后表现为「咪咕源空表」。
	// 现「央视」节点是 `1ff892f2…`；而分类级 id（卫视/地方/体育/新闻/热门…）自 2024-03
	// 起未变，且**任何分类节点都会回完整 12 分类的 liveList**，因此入口可以互为备份。
	MiguDefaultVomsID = "0847b3f6c08a4ca28f85ba5701268424"

	// MiguMinRootCategories 根节点退化阈值：分类数低于它就换下一个入口重试。
	// 健康响应是 12 个分类，被冻结的占位响应只有 1 个。
	MiguMinRootCategories = 2

	// MiguMinChannels 退化守卫阈值：低于这个数就当「上游异常」。
	// 2026-12-03 实测占位响应是「1 分类 1 频道」（dataVersion 20251110），
	// 不加这道闸门的话，一次退化响应会把用户已经拉到的整份频道列表洗成 1 个。
	MiguMinChannels = 10
)

// MiguBootstrapVomsIDs 入口候选（顺序尝试，首个「分类数够 MiguMinRootCategories」的胜出）。
//
// 都是分类级节点：id 自 2024-03 的公开脚本至今未变，且各自都能返回完整分类表。
// 留多个是为了某个节点将来再被冻结时能自愈 —— 入口腐烂是**已经发生过一次**的故障模式。
var MiguBootstrapVomsIDs = []string{
	MiguDefaultVomsID,                  // 卫视
	"855e9adc91b04ea18ef3f2dbd43f495b", // 地方
	"7538163cdac044398cb292ecf75db4e0", // 体育
	"c584f67ad63f4bc983c31de3a9be977c", // 新闻
	"e7716fea6aa1483c80cfc10b7795fcb8", // 热门
}

// MiguGroupPriority 分类优先级：同一个 pid 出现在多个分类时归到最靠前的那个。
// 未列出的分类排在后面（保持上游出现顺序）。
var MiguGroupPriority = []string{"央视", "卫视", "地方", "体育", "影视", "新闻", "教育", "热门"}

// MiguCategory 一个分类节点。
type MiguCategory struct {
	Name   string `json:"name"`
	VomsID string `json:"vomsID"`
}

// MiguRaw 上游一条频道（未映射）。
type MiguRaw struct {
	Name string
	PID  string
	Logo string
}

// MiguChannel 映射后的频道（可直接进 LiveChannelView）。
type MiguChannel struct {
	Name  string `json:"name"`
	Group string `json:"group"`
	Logo  string `json:"logo"`
	URL   string `json:"url"`
	// PID 保留一份：阶段 2 端侧签名要按 pid 取流，覆盖层键也用 url（含 pid）。
	PID string `json:"pid"`
}

// MiguTree 缓存值（v1:live:migu:tree:{vomsId}）。
type MiguTree struct {
	FetchedAt int64         `json:"fetchedAt"` // 拉取时刻（ms）：刷新阈值按它判断，不靠 TTL 到期
	Channels  []MiguChannel `json:"channels"`
}

// ---- 上游 JSON 载体（字段名与上游一致；多余字段忽略） ----

type miguResp struct {
	Code int       `json:"code"`
	Body miguBody  `json:"body"`
}

type miguBody struct {
	LiveList []MiguCategory `json:"liveList"`
	DataList []miguDataItem `json:"dataList"`
}

type miguDataItem struct {
	Name string          `json:"name"`
	PID  string          `json:"pID"`
	Pics json.RawMessage `json:"pics"`
}

// ParseMiguCategories 解析根节点的分类列表。
func ParseMiguCategories(body []byte) ([]MiguCategory, error) {
	var r miguResp
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, fmt.Errorf("migu 频道树 JSON 解析失败: %w", err)
	}
	if r.Code != 200 && r.Code != 0 {
		return nil, fmt.Errorf("migu 频道树返回 code=%d", r.Code)
	}
	out := make([]MiguCategory, 0, len(r.Body.LiveList))
	for _, c := range r.Body.LiveList {
		name := strings.TrimSpace(c.Name)
		voms := strings.TrimSpace(c.VomsID)
		if name == "" || voms == "" {
			continue
		}
		out = append(out, MiguCategory{Name: name, VomsID: voms})
	}
	return out, nil
}

// ParseMiguChannels 解析某个分类节点下的频道列表。
func ParseMiguChannels(body []byte) ([]MiguRaw, error) {
	var r miguResp
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, fmt.Errorf("migu 频道 JSON 解析失败: %w", err)
	}
	if r.Code != 200 && r.Code != 0 {
		return nil, fmt.Errorf("migu 频道返回 code=%d", r.Code)
	}
	out := make([]MiguRaw, 0, len(r.Body.DataList))
	for _, it := range r.Body.DataList {
		name := strings.TrimSpace(it.Name)
		pid := strings.TrimSpace(it.PID)
		if name == "" || pid == "" {
			continue
		}
		out = append(out, MiguRaw{Name: name, PID: pid, Logo: miguLogo(it.Pics)})
	}
	return out, nil
}

// miguLogo 从 pics 里挑一个可用台标。
//
// 上游 `pics` 的形态不稳定：真实响应是 {"highResolutionV":"https://...jpg"}，
// 但实测也出现过 {"highResolutionV":"jpg"}（只有后缀没有地址）。
// 因此**只接受 http(s) 开头的值**，其它一律当没有——宁缺勿错，别把 "jpg" 当图标地址发出去。
func miguLogo(raw json.RawMessage) string {
	if len(raw) == 0 {
		return ""
	}
	var m map[string]any
	if err := json.Unmarshal(raw, &m); err != nil {
		return ""
	}
	// 竖版优先（列表里竖版更好看），再方图/横版
	for _, k := range []string{"highResolutionV", "highResolutionH", "square", "icon", "logo", "pic"} {
		v, ok := m[k]
		if !ok {
			continue
		}
		s, _ := v.(string)
		s = strings.TrimSpace(s)
		if strings.HasPrefix(s, "http://") || strings.HasPrefix(s, "https://") {
			return s
		}
	}
	return ""
}

// groupRank 分类排序权重（越小越靠前）；未列出的分类排在已知分类之后。
func groupRank(name string) int {
	for i, g := range MiguGroupPriority {
		if g == name {
			return i
		}
	}
	return len(MiguGroupPriority)
}

// BuildMiguChannels 合并「分类 + 各分类下的频道」：
//   - 分类按优先级排序（央视 > 卫视 > 地方 > … > 其它，同权重保持上游顺序）；
//   - 同一 pid 只保留第一次出现（按上面的分类顺序，先到先得）；
//   - URL 用虚拟地址 migu://<pid>?f=flv|hls（阶段 2 端侧签名取流）。
//
// 纯函数，便于单测（不碰网络、不碰缓存）。
func BuildMiguChannels(cats []MiguCategory, byVoms map[string][]MiguRaw, flv bool) []MiguChannel {
	ordered := make([]MiguCategory, len(cats))
	copy(ordered, cats)
	sort.SliceStable(ordered, func(i, j int) bool {
		return groupRank(ordered[i].Name) < groupRank(ordered[j].Name)
	})

	format := "flv"
	if !flv {
		format = "hls"
	}
	seen := make(map[string]struct{}, 256)
	out := make([]MiguChannel, 0, 256)
	for _, c := range ordered {
		for _, raw := range byVoms[c.VomsID] {
			if _, dup := seen[raw.PID]; dup {
				continue
			}
			seen[raw.PID] = struct{}{}
			out = append(out, MiguChannel{
				Name:  raw.Name,
				Group: c.Name,
				Logo:  raw.Logo,
				URL:   MiguVirtualURL(raw.PID, format),
				PID:   raw.PID,
			})
		}
	}
	return out
}

// MiguVirtualURL 生成虚拟频道地址 migu://<pid>?f=<flv|hls>。
//
// 用 url.URL 拼装而不是字符串模板：pID 理论上可能是脏数据（含空格/冒号），
// 拼错了会让端侧工厂判不出 scheme，表现是「频道点开就报错」且难排查。
func MiguVirtualURL(pid, format string) string {
	if format != "hls" {
		format = "flv"
	}
	u := url.URL{Scheme: "migu", Host: pid}
	q := url.Values{}
	q.Set("f", format)
	u.RawQuery = q.Encode()
	return u.String()
}

// IsMiguVirtualURL 判断是否咪咕虚拟地址。
func IsMiguVirtualURL(u string) bool {
	return strings.HasPrefix(strings.ToLower(strings.TrimSpace(u)), "migu:")
}

// isPlaceholderPID 判断是否是「同一位重复」的占位号（111111 / 0000 这类）。
// 不用正则：Go 的 RE2 不支持反向引用，编译期会直接 panic。
func isPlaceholderPID(pid string) bool {
	if len(pid) < 4 {
		return false
	}
	c := pid[0]
	if c < '0' || c > '9' {
		return false
	}
	for i := 1; i < len(pid); i++ {
		if pid[i] != c {
			return false
		}
	}
	return true
}

// IsDegenerateMiguTree 上游退化守卫。
//
// 2026-12-03 实测该接口已降级成「1 分类 1 频道，pID=111111」；这类响应**必须**当失败处理，
// 否则一次抖动就会把用户已经拉好的频道列表洗掉（方案 §4.2「拉取失败必须回落旧值」）。
func IsDegenerateMiguTree(chs []MiguChannel) bool {
	if len(chs) < MiguMinChannels {
		return true
	}
	placeholder := 0
	for _, c := range chs {
		if isPlaceholderPID(c.PID) {
			placeholder++
		}
	}
	// 过半是占位号 → 视为退化（真实频道 pID 是随机数字，不会大面积重复同一位）
	return placeholder*2 > len(chs)
}
