package service

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/live"
	"server/internal/taskcenter"
)

// 直播源频道解析缓存：源站清单低频变更，30min 足够新鲜；空解析（拉不到/解析为空）
// 负缓存 5min，避免源站抖动时每请求都打源站。
const (
	liveChannelsTTL    = 30 * time.Minute
	liveChannelsNegTTL = 5 * time.Minute
	liveChanPatFmt     = "v1:live:ch:%d:*" // 单源频道缓存失效 pattern（SCAN）
)

// LiveSourceBrief 公开直播源（不含 url/remark —— 频道地址属于内部信息）。
type LiveSourceBrief struct {
	ID   int64  `json:"id"`
	Name string `json:"name"`
}

// LiveSourcesResp 公开直播源列表。
type LiveSourcesResp struct {
	Sources []LiveSourceBrief `json:"sources"`
}

// LiveChannelView 公开直播频道。
// Alive/CORS 为探源结果（nil = 未探测）：CORS=false → 浏览器跨域拉不到流（前台置灰"跨域受限"）；
// Alive=false → 流不可达（前台置灰"离线"）。两项独立。
type LiveChannelView struct {
	Name    string `json:"name"`
	Group   string `json:"group"`
	Logo    string `json:"logo"`
	URL     string `json:"url"`
	TvgID   string `json:"tvgId,omitempty"`   // EPG 匹配首选键（m3u tvg-id）
	TvgName string `json:"tvgName,omitempty"` // EPG 匹配兜底键（m3u tvg-name）
	Alive   *bool  `json:"alive,omitempty"`
	CORS    *bool  `json:"cors,omitempty"`
	// HealthAt 最近一次探测时间（ms）；无记录不返回。
	HealthAt *int64 `json:"healthAt,omitempty"`
}

// LiveChannelsResp 直播源频道列表（解析自 m3u，带缓存）。
type LiveChannelsResp struct {
	ID       int64             `json:"id"`
	Name     string            `json:"name"`
	Channels []LiveChannelView `json:"channels"`
	// NativeOnly 该源的频道只能在原生播放器里播（咪咕 migu:// 需端侧签名取流）。
	// Web 端据此置灰并提示「需在 App 内播放」，不去尝试 hls.js/mpegts。
	NativeOnly bool `json:"nativeOnly,omitempty"`
}

// liveChannelsRespOf 由解析结果构造公开频道列表响应。
//
// 抽出来是为了让「cache-aside 读」与「定时预热」写进缓存的**是同一份结构** ——
// 两处各写一遍映射，字段一改就会一半新一半旧。
func liveChannelsRespOf(src *entity.LiveSource, chs []live.Channel) LiveChannelsResp {
	out := make([]LiveChannelView, 0, len(chs))
	for i := range chs {
		// 英文源（iptv-org 等）套内置中文名；没映射就沿用解析名（宁缺勿错）。
		// 这里只改展示名，Group/TvgID 等原样保留；DB 覆盖层随后还能再盖一层。
		name := chs[i].Name
		if cn := live.CNNameFor(chs[i].TvgID, chs[i].Name); cn != "" {
			name = cn
		}
		out = append(out, LiveChannelView{
			Name:    name,
			Group:   chs[i].Group,
			Logo:    chs[i].Logo,
			URL:     chs[i].URL,
			TvgID:   chs[i].TvgID,
			TvgName: chs[i].TvgName,
		})
	}
	return LiveChannelsResp{ID: src.Id, Name: src.Name, Channels: out}
}

// LiveSourceInput 管理端直播源写入（Create 全字段 / Update 整体覆盖）。
type LiveSourceInput struct {
	Name   string `json:"name"`
	URL    string `json:"url"`
	Remark string `json:"remark"`
	Sort   int    `json:"sort"`
	State  *int8  `json:"state"` // nil = 默认启用(0)；与站内开关同口径 0 启用 / 1 停用
	// EPG 节目单地址（XMLTV）；空 = 该源不提供节目单（存量源默认空，行为不变）
	EPGURL string `json:"epgUrl"`
	// 源类型（迁移 000079）：0/缺省 = m3u 播放列表；1 = 咪咕内置（此时 URL 存 vomsID，可空）
	Kind int8 `json:"kind"`
}

// LiveService 直播源服务（公开频道解析 + 管理端 CRUD + 频道覆盖层/探源）。
type LiveService struct {
	repo    repository.LiveSourceRepository
	state   repository.LiveChannelStateRepository
	client  *live.Client
	probeHC *http.Client // 探源基 client(transport 复用连接池; 每次探源套独立超时)
	// miguBase 咪咕频道树基地址（末尾带 /）。默认走官方域名；
	// 单独成字段是为了测试能指向 httptest（否则整条链路无法离线验证）。
	miguBase string

	// epgDefaultURL 源没配 epg_url 时回落的节目单地址（见 epgURLFor）。
	// 空 = 不回落；单独成字段同样是为了测试能指向 httptest。
	epgDefaultURL string

	// miguEntries 咪咕频道树入口候选（空 = 用 live.MiguBootstrapVomsIDs）。
	// 入口是会腐烂的：2026-12-03 就发生过「原央视节点被冻结成占位」，所以要轮询。
	// 单独成字段是为了测试能把入口钉死在自己的 fixture 根上。
	miguEntries []string

	// pauseMu/pauses 预热任务的「接口间隔」：按任务类型分开存 ——
	// 同一个 LiveService 被三个预热任务共用，各自间隔不同（EPG 单请求大、
	// 频道列表请求小而多），共用一个值会串味。由任务中心在执行前按生效配置注入。
	pauseMu sync.Mutex
	pauses  map[string]int // taskType -> 毫秒

	// anomalies 异常突发监控：同一 (源, 数据面) 短时多次失败 → 触发一次自愈刷新。
	// 纯内存 + 冷却 + 连续失败退避，避免「坏源 → 无限刷新」。
	anomalies *live.AnomalyTracker
}

// liveRefreshPauseDefault 未注入配置时的默认调用间隔。
// 直播源普遍对高频拉取敏感（部分源站会直接封 IP），预热宁可慢一点：
// 300ms 对「9 次分类请求」和「几十个源」都是可接受的量级。
const liveRefreshPauseDefault = 300 * time.Millisecond

// liveAnomalyHealTimeout 单次自愈刷新的超时上限。
// EPG 全量有 45s 级（FetchBig），给 2 分钟足够，又不至于让 goroutine 挂太久。
const liveAnomalyHealTimeout = 2 * time.Minute

// SetRefreshPause 注入某类预热任务的接口间隔（毫秒）。0 = 不等待；负数按 0 处理。
func (s *LiveService) SetRefreshPause(taskType string, ms int) {
	if s == nil {
		return
	}
	if ms < 0 {
		ms = 0
	}
	s.pauseMu.Lock()
	defer s.pauseMu.Unlock()
	if s.pauses == nil {
		s.pauses = make(map[string]int)
	}
	s.pauses[taskType] = ms
}

// pauseBetween 两次上游调用之间等待。返回 false 表示 ctx 已取消，调用方应立即收尾。
func (s *LiveService) pauseBetween(ctx context.Context, taskType string) bool {
	ms, ok := -1, false
	s.pauseMu.Lock()
	if s.pauses != nil {
		ms, ok = s.pauses[taskType]
	}
	s.pauseMu.Unlock()
	d := liveRefreshPauseDefault
	if ok {
		d = time.Duration(ms) * time.Millisecond
	}
	if d <= 0 {
		return ctx.Err() == nil
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-t.C:
		return true
	}
}

// NewLiveService 构造直播源服务。
func NewLiveService(repo repository.LiveSourceRepository, state repository.LiveChannelStateRepository, client *live.Client) *LiveService {
	return &LiveService{
		repo:      repo,
		state:     state,
		client:    client,
		probeHC:   &http.Client{Timeout: liveProbeTimeout},
		miguBase:  miguTreeBaseDefault,
		anomalies: live.NewAnomalyTracker(live.DefaultAnomalyConfig()),
		// epgDefaultURL 不在这里读环境变量：单元测试要求离线可跑。装配层（cmd/server）
		// 调 ApplyEPGDefaultURLFromEnv() 注入，测试按需自己设。
	}
}

// liveProbeTimeout 探源超时(与 live.ProbeChannel 内部一致, 由 handler 层总超时兜底)。
const liveProbeTimeout = 10 * time.Second

// liveHealthTTL 探源结果缓存: 手动触发式, 7d 足够覆盖一次运维周期。
const liveHealthTTL = 7 * 24 * time.Hour

// liveProbeConcurrency 批量探源并发上限: 150 频道 × 8s 超时 / 24 ≈ 最坏 50s(在 manage 前端 80s 超时内)。
const liveProbeConcurrency = 24

// LiveSources 公开：启用的直播源列表（行数极小，直查不做缓存）。
func (s *LiveService) LiveSources(ctx context.Context) (LiveSourcesResp, error) {
	list, err := s.repo.ListEnabled(ctx)
	if err != nil {
		return LiveSourcesResp{}, err
	}
	out := make([]LiveSourceBrief, 0, len(list))
	for i := range list {
		out = append(out, LiveSourceBrief{ID: list[i].Id, Name: list[i].Name})
	}
	return LiveSourcesResp{Sources: out}, nil
}

// LiveChannels 公开：解析指定直播源的 m3u 出频道列表（缓存 30min/负 5min）。
// 停用/不存在的源一律 404（不泄露存在性）。
func (s *LiveService) LiveChannels(ctx context.Context, id int64) (LiveChannelsResp, error) {
	src, err := s.repo.Get(ctx, id)
	if err != nil {
		return LiveChannelsResp{}, err
	}
	if src.State != entity.LiveSourceEnabled {
		return LiveChannelsResp{}, domain.ErrNotFound
	}
	// I3：仅 state 判断挡不住按 id 直连 —— 处于停用期的源一律不可见
	if src.DisabledUntil != 0 && src.DisabledUntil > time.Now().UnixMilli() {
		return LiveChannelsResp{}, domain.ErrNotFound
	}
	// 咪咕内置源：频道来自频道树（migu://虚拟地址），不走 m3u 解析链路
	if src.Kind == entity.LiveSourceKindMigu {
		views, merr := s.miguChannels(ctx, src)
		if merr != nil {
			return LiveChannelsResp{}, merr
		}
		if views == nil {
			views = []LiveChannelView{}
		}
		resp := LiveChannelsResp{ID: src.Id, Name: src.Name, Channels: views, NativeOnly: true}
		s.applyChannelOverrides(ctx, src.Id, &resp)
		return resp, nil
	}

	urlKey := cache.EpKeyOf(src.URL)
	resp, found, err := cache.GetOrLoadTTL(ctx, cache.KeyLiveChannels(src.Id, urlKey), liveChannelsTTL, liveChannelsNegTTL,
		func(ctx context.Context) (LiveChannelsResp, bool, error) {
			text, err := s.client.Fetch(ctx, src.URL)
			if err != nil {
				// 拉取失败也计入负缓存(5min)：死源不回源（否则每请求最长等上游超时 8s），
				// TTL 到期自动重试，无需人工干预。日志留痕便于排障
				log.Printf("[live] source %d(%s) 拉取失败(负缓存 5min): %v", src.Id, src.Name, err)
				return LiveChannelsResp{}, false, nil
			}
			chs := live.ParsePlaylist(text)
			// I4：用户端实际能拉到频道就是"源活着"，按失败过才清零，避免每请求都写库
			if src.FailStreak > 0 && len(chs) > 0 {
				if err := s.repo.RecordLiveSourceSuccess(ctx, src.Id); err != nil {
					log.Printf("[live] source %d 成功清零失败: %v", src.Id, err)
				}
			}
			resp := liveChannelsRespOf(src, chs)
			return resp, len(resp.Channels) > 0, nil
		})
	if err != nil {
		return LiveChannelsResp{}, err
	}
	// 负缓存命中回零值结构：channels:null 违背契约, 归一为空数组（id/name 回填源信息）
	if resp.Channels == nil {
		resp.Channels = []LiveChannelView{}
		resp.ID = src.Id
		resp.Name = src.Name
	}
	// 合并覆盖层(隐藏/改名/自定义频道追加)。覆盖层读取失败仅降级(不挡频道列表)。
	// 探源交由浏览器端侧执行——服务器无 IPv6 出口导致 IPv6-only 源全标记不可达，
	// 但客户端浏览器通常有 IPv6 直连能力，服务端探测反而误伤可用频道。
	s.applyChannelOverrides(ctx, src.Id, &resp)
	// 异常判定用 **found**（解析层是否拿到有效频道），不用 len(resp.Channels)。
	//
	// 为什么：覆盖层是**人工意图**（管理员把频道全隐藏），不是上游故障。若拿覆盖层之后
	// 的空列表判异常，会走进一条永久循环 —— 自愈走 warmOneChannelList（不经覆盖层）
	// 总能"成功"，而 Done(success=true) 会清零冷却，于是「每 3 次请求换 1 次完整上游拉取」
	// 永远停不下来，而用户的隐藏设置也永远不会被尊重。
	if !found {
		s.noteAnomaly(src.Id, live.AnomalyChannels)
	}
	return resp, nil
}

// loadEPGDoc 取该源的节目单文档（26h 缓存 / 10min 负缓存）。
// 单频道接口与批量接口共用这一处，避免两条路的缓存口径漂移。
func (s *LiveService) loadEPGDoc(ctx context.Context, src *entity.LiveSource) (*live.EPG, error) {
	epgURL := s.epgURLFor(src)
	urlKey := cache.EpKeyOf(epgURL)
	key := cache.KeyLiveEPG(src.Id, urlKey)
	prevKey := key + ":prev"

	doc, _, err := cache.GetOrLoadTTL(ctx, key, liveEPGTTL, liveEPGNegTTL,
		func(ctx context.Context) (*live.EPG, bool, error) {
			d, ok := s.fetchEPG(ctx, epgURL, prevKey)
			return d, ok, nil // ok=false → 写负缓存 10min，避免源站抖动时每请求都回源
		})
	if err != nil || doc != nil {
		return doc, err
	}

	// 走到这里 = 拉取失败或**判了退化**（fetchEPG 都返回 found=false）。
	//
	// 必须回落到 :prev：退化守卫的本意是「保住上一版继续服务」，而 GET 路
	// （正缓存过期后的首次回源）才是线上主路径 —— 只把旧值留在 :prev 里没人读，
	// 用户拿到的就是「没有节目单」，与决策意图相反，且会在源端真缩水时造成
	// 整段空窗（每 10min 回源一次全量 XMLTV 却始终被同一个守卫拒掉）。
	if prev, ok := cache.Get[*live.EPG](ctx, prevKey); ok && prev != nil && len(prev.ByChannel) > 0 {
		// 用短 TTL 覆盖刚写入的负缓存：① 让 30min 内的请求直接命中，不必每次
		// 反序列化一份完整文档；② 不让过期数据被当成 26h 新鲜数据固化。
		if serr := cache.Set(ctx, key, liveEPGDegradedTTL, prev); serr != nil {
			log.Printf("[live] epg 退化回落写缓存失败(不影响本次返回): %v", serr)
		}
		log.Printf("[live] epg 源 %d(%s) 回落上一版节目单（%d 频道，最多再保留 30min）",
			src.Id, src.Name, len(prev.ByChannel))
		return prev, nil
	}
	return nil, nil
}

// LiveEPGNowItem 一条频道的「正在播 / 接下来」。
//
// 以频道 URL 为键（不是 tvgId）：频道未必有 tvgId（靠 names 兜底匹配），
// 而 URL 是前端手里已有的唯一标识，直接对齐不会错位。
type LiveEPGNowItem struct {
	URL  string             `json:"url"`
	Now  *live.EPGProgramme `json:"now,omitempty"`
	Next *live.EPGProgramme `json:"next,omitempty"`
}

// LiveEPGNowResp 整源频道的当前节目（列表页一次拿全，避免逐频道 N 次请求）。
type LiveEPGNowResp struct {
	SourceID int64            `json:"sourceId"`
	Channels []LiveEPGNowItem `json:"channels"`
}

// LiveEPGNow 批量返回该源所有频道的「正在播 / 接下来」。
//
// 用于直播页频道列表：逐频道调 /epg 会有 N 次请求，这里一次算完。
// 未配 epg_url / 咪咕源 / 文档不可用 → 返回空数组（前端完全不渲染，与现状一致）。
func (s *LiveService) LiveEPGNow(ctx context.Context, id int64) (LiveEPGNowResp, error) {
	src, err := s.repo.Get(ctx, id)
	if err != nil {
		return LiveEPGNowResp{}, err
	}
	if src.State != entity.LiveSourceEnabled {
		return LiveEPGNowResp{}, domain.ErrNotFound
	}
	if src.DisabledUntil != 0 && src.DisabledUntil > time.Now().UnixMilli() {
		return LiveEPGNowResp{}, domain.ErrNotFound
	}
	empty := LiveEPGNowResp{SourceID: src.Id, Channels: []LiveEPGNowItem{}}
	// 没有可用节目单地址（自身没配且已关闭默认回落）→ 空数组，前端不渲染。
	// 注：咪咕源以前被排除在外（频道是虚拟地址、没 epg_url），2026-12-04 起同样参与 ——
	// 它的频道名（CCTV1综合 / 东方卫视 …）能和 CN EPG 的 display-name 对上。
	if s.epgURLFor(src) == "" {
		return empty, nil
	}
	doc, err := s.loadEPGDoc(ctx, src)
	if err != nil {
		return LiveEPGNowResp{}, err
	}
	if doc == nil {
		s.noteAnomaly(src.Id, live.AnomalyEPG) // 拉不到/解析失败（含负缓存命中）
		return empty, nil
	}

	chs, err := s.LiveChannels(ctx, id)
	if err != nil {
		return LiveEPGNowResp{}, err
	}
	nowMs := time.Now().UnixMilli()
	out := make([]LiveEPGNowItem, 0, len(chs.Channels))
	for _, ch := range chs.Channels {
		if ch.URL == "" {
			continue
		}
		matched := doc.MatchChannelID(ch.TvgID, ch.TvgName, ch.Name)
		if matched == "" {
			continue // 宁缺勿错：匹配不上就不渲染
		}
		item := LiveEPGNowItem{URL: ch.URL}
		if p, ok := doc.Now(matched, nowMs); ok {
			item.Now = &p
		}
		if p, ok := doc.Next(matched, nowMs); ok {
			item.Next = &p
		}
		if item.Now == nil && item.Next == nil {
			continue
		}
		out = append(out, item)
	}
	return LiveEPGNowResp{SourceID: src.Id, Channels: out}, nil
}

// LiveEPGChannel 单个频道的节目单（now/next + 节目列表）。
type LiveEPGChannel struct {
	ChannelID string              `json:"channelId"`
	Programs  []live.EPGProgramme `json:"programs"`
	Now       *live.EPGProgramme  `json:"now,omitempty"`
	Next      *live.EPGProgramme  `json:"next,omitempty"`
}

// LiveEPGResp 直播源节目单响应。
//
// TvgID 为**实际匹配到的** EPG 频道 id（多级匹配结果）；为空表示没匹配上 —— 前端据此
// 判定「无数据不渲染」，而不是渲染一列空节目。
type LiveEPGResp struct {
	SourceID int64               `json:"sourceId"`
	TvgID    string              `json:"tvgId"`
	Programs []live.EPGProgramme `json:"programs"`
	Now      *live.EPGProgramme  `json:"now,omitempty"`
	Next     *live.EPGProgramme  `json:"next,omitempty"`
}

// liveEPGTTL 节目单缓存 TTL。
//
// **必须 ≥ 刷新周期**：节目单按天更新，若 TTL 短于刷新周期（如 8h TTL + 日更），
// 刷新后的缓存当天就会过期，出现大半天「节目单消失」的空窗。这里取 26h 覆盖一天。
const liveEPGTTL = 26 * time.Hour

// liveEPGNegTTL 拉取失败负缓存：短于正缓存，允许较快重试，但不至于每请求都打源站。
const liveEPGNegTTL = 10 * time.Minute

// liveEPGPrevTTL 上一版节目单的保留时长。
//
// 两个用途：① 退化比较的基准；② 退化/失败时**回落给用户看的旧文档**。
//
// 必须长于 liveEPGTTL：正缓存过期时基准不能跟着消失，否则守卫形同虚设。
// 但**不能太长**：它同时决定「源端真缩水时最多空窗多久」。原为 7 天，意味着
// 上游一旦改成分区域发布、只剩几个台，用户会连续一周看不到节目单；48h 是
// 「够兜住一次故障 + 真缩水时最多延迟两天」的折中。
const liveEPGPrevTTL = 48 * time.Hour

// liveEPGDegradedTTL 退化回落时写回正缓存的 TTL。
//
// 为什么不用 liveEPGTTL（26h）：回落的是**旧文档**，节目可能已经播完了。
// 用 26h 会把过期数据当新鲜数据固化一整天；用负缓存的 10min 又会让回源过密
// （30min 一次是可接受的回源频率，也够上游抖动恢复后及时换回新数据）。
const liveEPGDegradedTTL = 30 * time.Minute

// epgDegraded 判断新解析出的节目单是否「显著小于」上一版。
//
// 为什么需要：上游偶发返回残缺 EPG（只剩几个台），若直接覆盖，26h TTL 会让
// 节目单空掉一整天 —— 用户以为 EPG 坏了，实际只是那一次拉取残缺。
//
// 阈值用**相对**而非绝对：EPG 源大小差异极大（有的 700 个台、有的只有几个地方台），
// 绝对值必然误伤小源。新 < 旧的一半视为退化。
//
// 代价：源真实缩水一半时会被拒绝，用户看到的是回落的旧节目单；等 :prev 的 48h
// 过期后无基准可比即接受，所以**最多延迟两天**，不会永久卡住。
//
// 注意这个「两天」不是 26h：基准是独立键、TTL 独立于正缓存，不会跟着正缓存一起过期
// （早期注释写的「最多延迟一天」是错的，已按实际 TTL 更正）。
func epgDegraded(prevChannels, newChannels int) bool {
	if prevChannels <= 0 || newChannels <= 0 {
		return false // 无基准 / 新值为空（空值由调用方按失败处理）
	}
	return newChannels*2 < prevChannels
}

// epgUpcomingLimit 单次返回的节目条数上限（正在播 + 接下来）。
// 缓存里存的仍是「今天+明天」的完整节目集；这里只是按当前时刻裁剪响应体，
// 避免每次切频道都把整段节目集（几十上百条）发给端上。
const epgUpcomingLimit = 24

// liveEPGDefaultURLEnv 环境变量名：覆盖默认节目单地址（空字符串 = 关闭回落）。
const liveEPGDefaultURLEnv = "LIVE_EPG_DEFAULT_URL"

// liveEPGDefaultURLValue 默认节目单地址（CN 明文 XMLTV）。
// 末尾 #tz=+08:00 是**必要**的：该文件把北京墙上时钟标成 +0000，
// 不声明会整体偏 8 小时（2026-12-04 实测：新闻联播 19:00 标 +0000、朝闻天下 06:00 标 +0000）。
const liveEPGDefaultURLValue = "https://epg.pw/xmltv/epg_CN.xml#tz=+08:00"

// ApplyEPGDefaultURLFromEnv 由装配层调用：按环境变量注入默认节目单地址。
//
// 单独一个方法（而不是放进 NewLiveService）是为了让单测保持离线 —— 否则每个构造
// LiveService 的用例都会带上一份真实上游地址。
func (s *LiveService) ApplyEPGDefaultURLFromEnv() {
	s.epgDefaultURL = epgDefaultURLFromEnv()
}

// epgDefaultURLFromEnv 读取默认节目单地址（未设置用内置值；显式设为空串则关闭回落）。
func epgDefaultURLFromEnv() string {
	if v, ok := os.LookupEnv(liveEPGDefaultURLEnv); ok {
		return strings.TrimSpace(v)
	}
	return liveEPGDefaultURLValue
}

// liveEPGDefaultURL 缺省节目单源（2026-12-04 用户要求「都补节目单」）。
//
// 源自己配了 epg_url 就用它；没配则回落到这里 —— 否则每新增一个源都要人去补，
// 用户看到的就是「暂无节目单」。实测同一份 CN 明文 EPG 的频道命中率：
// fanmingming e.xml 26%（112 频道）/ epg.pw CN 66%（557 频道），故默认取后者。
//
// 可用环境变量 LIVE_EPG_DEFAULT_URL 覆盖（空字符串 = 关闭回落）。
func (s *LiveService) epgURLFor(src *entity.LiveSource) string {
	if src == nil {
		return ""
	}
	if u := strings.TrimSpace(src.EPGURL); u != "" {
		return u
	}
	return strings.TrimSpace(s.epgDefaultURL)
}

// LiveEPG 公开：取指定直播源某频道的节目单（XMLTV，带缓存）。
//
// 匹配策略见 live.EPG.MatchChannelID（tvg-id → tvg-name → 归一化名），全不命中返回空
// 节目列表（宁缺勿错）。源未配置 epg_url 时返回空，不报错（前端按「无数据不渲染」处理）。
func (s *LiveService) LiveEPG(ctx context.Context, id int64, tvgID, tvgName, channelName string) (LiveEPGResp, error) {
	src, err := s.repo.Get(ctx, id)
	if err != nil {
		return LiveEPGResp{}, err
	}
	if src.State != entity.LiveSourceEnabled {
		return LiveEPGResp{}, domain.ErrNotFound
	}
	if src.DisabledUntil != 0 && src.DisabledUntil > time.Now().UnixMilli() {
		return LiveEPGResp{}, domain.ErrNotFound
	}
	if s.epgURLFor(src) == "" {
		// 没有可用节目单地址：不是错误，返回空（前端不渲染）
		return LiveEPGResp{SourceID: src.Id, Programs: []live.EPGProgramme{}}, nil
	}

	epgDoc, err := s.loadEPGDoc(ctx, src)
	if err != nil {
		return LiveEPGResp{}, err
	}

	resp := LiveEPGResp{SourceID: src.Id, Programs: []live.EPGProgramme{}}
	if epgDoc == nil {
		s.noteAnomaly(src.Id, live.AnomalyEPG) // 拉不到/解析失败（含负缓存命中）
		return resp, nil
	}
	matched := epgDoc.MatchChannelID(tvgID, tvgName, channelName)
	if matched == "" {
		return resp, nil // 没匹配上：宁缺勿错，前端不渲染
	}
	resp.TvgID = matched
	nowMs := time.Now().UnixMilli()
	if list, ok := epgDoc.ByChannel[matched]; ok {
		// 请求时裁剪：只给「正在播 + 接下来 N 条」。裁剪必须发生在**请求时**而不是
		// 缓存时 —— 否则窗口会被固化在刷新那一刻，「正在播」随时间推移就失真了。
		resp.Programs = live.ProgrammesFrom(list, nowMs, epgUpcomingLimit)
	}
	if p, ok := epgDoc.Now(matched, nowMs); ok {
		resp.Now = &p
	}
	if p, ok := epgDoc.Next(matched, nowMs); ok {
		resp.Next = &p
	}
	return resp, nil
}

// fetchEPG 拉取并解析一份 XMLTV 节目单。
//
// ok=false 的统一含义：拉不到 / 解析失败 / 解析出 0 个频道 —— 三种都按「这份 EPG 当前
// 不可用」处理（调用方据此写负缓存或保留旧值），不细分错误种类以免上层分支膨胀。
func (s *LiveService) fetchEPG(ctx context.Context, epgURL, prevKey string) (*live.EPG, bool) {
	// 地址可能带 #tz= 时区声明（见 live.SplitEPGTZ）：
	//   - 取数必须用去掉 fragment 的地址，否则拼进 HTTP 请求会 400；
	//   - 声明存在时按声明的时区解释墙上时钟 —— 国内不少 XMLTV 把北京时间标成 +0000，
	//     按声明解释会整体偏 8 小时，表现就是「节目单正在播的跟画面对不上」。
	fetchURL, loc, tzDeclared := live.SplitEPGTZ(epgURL)
	if !tzDeclared && strings.Contains(epgURL, "#") {
		// fragment 存在但不是合法的 #tz=XX:XX（写错/无关片段）：
		// 取数照旧（fragment 不会发给上游），但解析退回「按文件自称偏移」，
		// 这种静默降级正是「节目单整体偏 8 小时」最难查的形态，所以打一条告警。
		log.Printf("[live] epg 地址的 fragment 不是合法时区声明（按文件自称偏移解析）: %s", epgURL)
	}
	// FetchBig：节目单体积大（明文数 MB / 十几秒），不能用 m3u 的 8s client
	text, err := s.client.FetchBig(ctx, fetchURL)
	if err != nil {
		log.Printf("[live] epg 拉取失败 %s: %v", fetchURL, err)
		return nil, false
	}
	doc, err := live.ParseXMLTVIn(strings.NewReader(text), loc)
	if err != nil {
		log.Printf("[live] epg 解析失败 %s: %v", fetchURL, err)
		return nil, false
	}
	if len(doc.ByChannel) == 0 {
		return nil, false
	}
	// 退化守卫：与上一版比频道数，明显缩水就保留旧值（写 prev 也一并跳过，
	// 否则残缺数据会把基准也污染掉，第二天就没得比了）。
	if prevKey != "" {
		if prev, hasPrev := cache.Get[live.EPG](ctx, prevKey); hasPrev {
			if epgDegraded(len(prev.ByChannel), len(doc.ByChannel)) {
				log.Printf("[live] EPG 疑似退化（上一版 %d 频道 → 本次 %d），保留旧值 %s",
					len(prev.ByChannel), len(doc.ByChannel), fetchURL)
				return nil, false
			}
		}
		if err := cache.Set(ctx, prevKey, liveEPGPrevTTL, doc); err != nil {
			log.Printf("[live] EPG 基准写入失败(不影响本次): %v", err)
		}
	}
	return doc, true
}

// EPGRefreshResult 一次节目单刷新的结果汇总（任务台账回传用）。
type EPGRefreshResult struct {
	Total  int // 参与刷新的源数（启用 + 配了 epg_url + 未被阶梯停用）
	OK     int // 成功写入缓存
	Failed int // 拉取/解析失败（**旧缓存保留**）
}

// RefreshEPGAll 预热刷新所有「启用且配了 epg_url」的源的节目单缓存。
//
// 为什么要有它：GET 路是 cache-aside 按需加载，缓存 miss 时首个访问者要承担整份
// XMLTV 的抓取 + 解析（实测全量 CN 明文 12~14s / gz ~3s）。日更 EPG 又不能让缓存空窗，
// 所以在低峰定时预热，把这段延迟移出用户路径。
//
// 失败语义：单源失败**不影响其它源**，且**不写不删**（旧缓存原样保留）——
// 否则一次源站抖动会让节目单突然消失一整天。
func (s *LiveService) RefreshEPGAll(ctx context.Context) (EPGRefreshResult, error) {
	srcs, err := s.repo.ListAll(ctx)
	if err != nil {
		return EPGRefreshResult{}, err
	}
	now := time.Now().UnixMilli()
	var res EPGRefreshResult
	for i := range srcs {
		src := srcs[i]
		if src.State != entity.LiveSourceEnabled {
			continue
		}
		if src.DisabledUntil != 0 && src.DisabledUntil > now {
			continue // 阶梯停用期内的源不刷，免得白打上游
		}
		if s.epgURLFor(&src) == "" {
			continue // 没有任何节目单地址（自身没配 + 默认回落已关闭）：不参与
		}
		res.Total++
		if s.refreshEPGOne(ctx, &src) {
			res.OK++
		} else {
			res.Failed++
		}
		// 失败也照常等间隔：负缓存只有 10min，快速失败连打仍然是压力
		if !s.pauseBetween(ctx, "epg_refresh") {
			break
		}
	}
	return res, nil
}

// refreshEPGOne 刷新单个源的节目单缓存。失败/解析为空一律不写（旧值继续服务）。
func (s *LiveService) refreshEPGOne(ctx context.Context, src *entity.LiveSource) bool {
	epgURL := s.epgURLFor(src)
	if epgURL == "" {
		return false
	}
	key := cache.KeyLiveEPG(src.Id, cache.EpKeyOf(epgURL))
	doc, ok := s.fetchEPG(ctx, epgURL, key+":prev")
	if !ok {
		return false
	}
	if err := cache.Set(ctx, key, liveEPGTTL, doc); err != nil {
		log.Printf("[live] epg 源 %d(%s) 写缓存失败: %v", src.Id, src.Name, err)
		return false
	}
	return true
}

// LiveRefreshResult 一次频道列表预热的结果（源级计数）。
type LiveRefreshResult struct {
	Total   int // 参与预热的源数（启用 + 未阶梯停用 + 类型匹配）
	OK      int // 成功写入缓存
	Failed  int // 拉取/解析失败或无有效频道（**旧缓存保留**）
	Skipped int // 阶梯停用期内跳过
}

// RefreshChannelListsAll 预热 m3u 源的频道列表缓存。
//
// 为什么要有它：GET 路是 cache-aside（30min TTL），过期后第一个访问者要等一次
// 完整的「抓 m3u + 解析 + 合并覆盖层」；坏源还会吃满 8s 超时。定时预热把这段
// 延迟移出用户路径，也让坏源在后台暴露而不是让用户先撞上。
//
// 与探源的关系：这里只拉 m3u 清单（1 次/源），不等于探源（探源会逐频道探测）。
// 咪咕源跳过（频道来自频道树，见 RefreshMiguTreeAll）。
func (s *LiveService) RefreshChannelListsAll(ctx context.Context) (LiveRefreshResult, error) {
	srcs, err := s.repo.ListAll(ctx)
	if err != nil {
		return LiveRefreshResult{}, err
	}
	now := time.Now().UnixMilli()
	var res LiveRefreshResult
	for i := range srcs {
		src := srcs[i]
		if ctx.Err() != nil {
			break
		}
		if src.State != entity.LiveSourceEnabled || src.Kind == entity.LiveSourceKindMigu {
			continue
		}
		if src.DisabledUntil != 0 && src.DisabledUntil > now {
			res.Skipped++
			continue
		}
		res.Total++
		if s.warmOneChannelList(ctx, &src) {
			res.OK++
		} else {
			res.Failed++
		}
		if !s.pauseBetween(ctx, "live_channels_refresh") {
			break
		}
	}
	return res, nil
}

// noteAnomaly 上报一次「该源该数据面又出问题了」，必要时触发一次自愈刷新。
//
// 必须**不阻塞请求**：判定是 O(1) 内存操作，真正的刷新在后台 goroutine 里做。
func (s *LiveService) noteAnomaly(sourceID int64, kind live.AnomalyKind) {
	if s == nil {
		return
	}
	if !s.anomalies.Observe(sourceID, kind, time.Now().UnixMilli()) {
		return
	}
	log.Printf("[live] 源 %d 的 %s 短时多次异常，触发一次自愈刷新", sourceID, kind)
	go s.selfHeal(sourceID, kind)
}

// selfHeal 后台自愈：按数据面刷新一次该源的数据，并把结果回报给监控器。
//
// 刷新失败不改缓存（各刷新方法内部已保证），最坏只是白跑一次请求；
// 连续失败会由 AnomalyTracker 升级为长退避，不会无限重试。
func (s *LiveService) selfHeal(sourceID int64, kind live.AnomalyKind) {
	ctx, cancel := context.WithTimeout(context.Background(), liveAnomalyHealTimeout)
	defer cancel()

	// 必须有 recover：这是一条裸 goroutine，Go 里任意 goroutine 未恢复的 panic 会终止
	// **整个进程**。而触发源是匿名公开请求的计数，等于把「服务器是否重启」交给外部输入决定。
	// 同仓 task_center_scheduler.go 的 safeRunTask 就是给后台任务兜 panic 的同款做法。
	//
	// 兜住之后**必须回报 Done(false)**：否则 inflight 永远为 true，
	// 该 (源, 数据面) 以后再也不会自愈（而且用户完全看不出来）。
	defer func() {
		if r := recover(); r != nil {
			log.Printf("[live] 自愈 panic 已拦截（源 %d, %s）: %v", sourceID, kind, r)
			s.anomalies.Done(sourceID, kind, false, time.Now().UnixMilli())
		}
	}()

	ok := s.healOnce(ctx, sourceID, kind)
	s.anomalies.Done(sourceID, kind, ok, time.Now().UnixMilli())
	if ok {
		log.Printf("[live] 源 %d 的 %s 自愈刷新成功", sourceID, kind)
		return
	}
	log.Printf("[live] 源 %d 的 %s 自愈刷新失败（保留旧缓存）", sourceID, kind)
}

// healOnce 按数据面做一次刷新，返回是否成功。
func (s *LiveService) healOnce(ctx context.Context, sourceID int64, kind live.AnomalyKind) bool {
	src, err := s.repo.Get(ctx, sourceID)
	if err != nil || src == nil || src.State != entity.LiveSourceEnabled {
		return false
	}
	switch kind {
	case live.AnomalyChannels:
		return s.warmOneChannelList(ctx, src)
	case live.AnomalyEPG:
		return s.refreshEPGOne(ctx, src)
	case live.AnomalyMiguTree:
		return s.refreshMiguTreeOne(ctx, src)
	}
	return false
}

// warmOneChannelList 预热单个 m3u 源的频道缓存：**先拉取、成功才写**。
//
// 为什么不复用 RefreshSourceChannels：那个是管理端「手动刷新」的语义 ——
// 拉完就**失效**缓存，让下一次读去重新抓。用在预热上等于「拉一遍然后扔掉」，
// 上游压力翻倍而缓存依旧是冷的。这里必须显式写入。
//
// 失败/空表一律不写：旧值继续服务（宁可用 30 分钟前的列表，也别让用户看到空频道）。
func (s *LiveService) warmOneChannelList(ctx context.Context, src *entity.LiveSource) bool {
	if src == nil {
		return false
	}
	// 预热必须**强制回源**：若改调 parseChannelsCached，第一轮把结果写进 raw 键之后，
	// 后续每一轮都命中自己写的缓存，预热等于空转（永远拿不到新频道）。
	fresh, err := s.fetchChannels(ctx, src)
	if err != nil {
		log.Printf("[live] 预热源 %d(%s) 拉取失败（保留旧缓存）: %v", src.Id, src.Name, err)
		return false
	}
	if len(fresh) == 0 {
		log.Printf("[live] 预热源 %d(%s) 无有效频道（保留旧缓存）", src.Id, src.Name)
		return false
	}
	resp := liveChannelsRespOf(src, fresh)
	key := cache.KeyLiveChannels(src.Id, cache.EpKeyOf(src.URL))
	if err := cache.Set(ctx, key, liveChannelsTTL, resp); err != nil {
		log.Printf("[live] 预热源 %d(%s) 写缓存失败: %v", src.Id, src.Name, err)
		return false
	}
	return true
}

// RefreshMiguTreeAll 预热咪咕源的频道树缓存。
//
// 频道树是「根 + 8 个分类」共 9 次上游请求（分类与分类之间由 fetchMiguTree 内的
// 间隔控制）。只处理咪咕类型且启用的源；退化响应按失败处理并保留旧缓存。
func (s *LiveService) RefreshMiguTreeAll(ctx context.Context) (LiveRefreshResult, error) {
	srcs, err := s.repo.ListAll(ctx)
	if err != nil {
		return LiveRefreshResult{}, err
	}
	now := time.Now().UnixMilli()
	var res LiveRefreshResult
	seen := make(map[string]bool) // 多个咪咕源可能指向同一 voms，别重复拉
	for i := range srcs {
		src := srcs[i]
		if ctx.Err() != nil {
			break
		}
		if src.State != entity.LiveSourceEnabled || src.Kind != entity.LiveSourceKindMigu {
			continue
		}
		if src.DisabledUntil != 0 && src.DisabledUntil > now {
			res.Skipped++
			continue
		}
		voms := strings.TrimSpace(src.URL)
		if voms == "" {
			voms = live.MiguDefaultVomsID
		}
		if seen[voms] {
			continue
		}
		seen[voms] = true

		key := cache.KeyLiveMiguTree(voms)
		res.Total++
		tree, ferr := s.fetchMiguTree(ctx, voms)
		if ferr != nil {
			log.Printf("[live] 预热咪咕频道树失败(保留旧缓存): %v", ferr)
			res.Failed++
			continue
		}
		if serr := cache.Set(ctx, key, miguTreeTTL, tree); serr != nil {
			log.Printf("[live] 咪咕频道树写缓存失败: %v", serr)
			res.Failed++
			continue
		}
		res.OK++
	}
	return res, nil
}

// applyChannelOverrides 合并频道覆盖层到解析结果：
//   - display_name 覆盖、hidden 过滤（解析频道）；
//   - is_custom=1 的条目作为自定义频道追加到尾部（组缺省"自定义"）。
//
// 覆盖层读取失败 → 原样返回(不挡播放)。
func (s *LiveService) applyChannelOverrides(ctx context.Context, sourceID int64, resp *LiveChannelsResp) {
	if s.state == nil {
		return
	}
	states, err := s.state.ListBySource(ctx, sourceID)
	if err != nil {
		log.Printf("[live] source %d 覆盖层读取失败(降级原样返回): %v", sourceID, err)
		return
	}
	if len(states) == 0 {
		return
	}
	byURL := make(map[string]entity.LiveChannelState, len(states))
	for _, st := range states {
		byURL[st.URL] = st
	}
	out := make([]LiveChannelView, 0, len(resp.Channels)+len(states))
	for _, ch := range resp.Channels {
		st, ok := byURL[ch.URL]
		if ok && st.Hidden == entity.LiveChannelHidden {
			continue // 解析频道被后台隐藏
		}
		if ok && st.DisplayName != "" {
			ch.Name = st.DisplayName
		}
		out = append(out, ch)
	}
	// 自定义频道追加(追加序 = state.id 升序); 与解析条目同 URL 的自定义行已在上面按覆盖处理
	for _, st := range states {
		if st.IsCustom != entity.LiveChannelCustom || st.Hidden == entity.LiveChannelHidden {
			continue
		}
		dup := false
		for _, ch := range out {
			if ch.URL == st.URL {
				dup = true
				break
			}
		}
		if dup {
			continue
		}
		group := st.GroupName
		if group == "" {
			group = "自定义"
		}
		out = append(out, LiveChannelView{Name: st.Name, Group: group, URL: st.URL})
	}
	resp.Channels = out
}

// attachHealth 批量读探源健康(MGET 一次), 有记录的频道补 alive/cors 标记。
// liveHealthRecord 探源健康缓存的存储形态（cache.KeyLiveHealth 的 value）。
// At = 最近一次探测时刻（ms）；旧记录无 at（0）→ 兼容读取不回填。
type liveHealthRecord struct {
	Alive bool  `json:"alive"`
	CORS  bool  `json:"cors"`
	At    int64 `json:"at,omitempty"`
}

// parseLiveHealthRecord 解析健康缓存值；空/非法返回 false（跳过该条）。
func parseLiveHealthRecord(raw string) (liveHealthRecord, bool) {
	if raw == "" {
		return liveHealthRecord{}, false
	}
	var h liveHealthRecord
	if json.Unmarshal([]byte(raw), &h) != nil {
		return liveHealthRecord{}, false
	}
	return h, true
}

func (s *LiveService) attachHealth(ctx context.Context, sourceID int64, chs []LiveChannelView) {
	if len(chs) == 0 {
		return
	}
	srcKey := cache.EpKeyOf(fmt.Sprintf("%d", sourceID))
	urlKeys := make([]string, len(chs))
	for i, ch := range chs {
		urlKeys[i] = cache.EpKeyOf(ch.URL)
	}
	raws, err := cache.LiveHealthGetAll(ctx, srcKey, urlKeys)
	if err != nil {
		log.Printf("[live] source %d 健康读取失败(降级无标记): %v", sourceID, err)
		return
	}
	for i, str := range raws {
		h, ok := parseLiveHealthRecord(str)
		if !ok {
			continue
		}
		a, c := h.Alive, h.CORS
		chs[i].Alive = &a
		chs[i].CORS = &c
		if h.At > 0 {
			at := h.At
			chs[i].HealthAt = &at
		}
	}
}

// LiveSourceManageView 管理端直播源视图 = 实体字段 + 派生的节目单来源三态。
//
// 为什么由后端判定：「跟随全局默认」取决于服务端环境变量 LIVE_EPG_DEFAULT_URL，
// 前端拿不到它是否开启，只能看到源的 epg_url 空 —— 那样「跟随全局」与「已关闭回落」
// 在界面上无法区分，会把「有节目单」的源误报成「未配置」。
//
// 嵌入 entity.LiveSource（匿名导出字段）→ JSON 内联展开，前端拿到的仍是扁平结构。
type LiveSourceManageView struct {
	entity.LiveSource
	// EPGSource 节目单来源：own=源自配地址 / global=跟随全局默认 / off=已关闭回落
	EPGSource string `json:"epgSource"`
}

// ListLiveSources 管理端：全量直播源（含停用）。
func (s *LiveService) ListLiveSources(ctx context.Context) ([]LiveSourceManageView, error) {
	list, err := s.repo.ListAll(ctx)
	if err != nil {
		return nil, err
	}
	out := make([]LiveSourceManageView, 0, len(list))
	for i := range list {
		out = append(out, LiveSourceManageView{
			LiveSource: list[i],
			EPGSource:  s.epgSourceOf(&list[i]),
		})
	}
	return out, nil
}

// epgSourceOf 节目单来源三态。与 epgURLFor 同源判定，避免两处口径漂移：
// 凡是 epgURLFor 能给出地址的，这里必定不是 off。
func (s *LiveService) epgSourceOf(src *entity.LiveSource) string {
	if src != nil && strings.TrimSpace(src.EPGURL) != "" {
		return "own"
	}
	if s != nil && strings.TrimSpace(s.epgDefaultURL) != "" {
		return "global"
	}
	return "off"
}

// CreateLiveSource 管理端：新增直播源。
func (s *LiveService) CreateLiveSource(ctx context.Context, in LiveSourceInput) (*entity.LiveSource, error) {
	e, err := in.validate()
	if err != nil {
		return nil, err
	}
	if err := s.repo.Create(ctx, e); err != nil {
		return nil, err
	}
	return e, nil
}

// UpdateLiveSource 管理端：整体覆盖直播源（地址变更 → 频道缓存键自然更换）。
// state 必填：整体覆盖语义下，缺省会导致停用中的源被静默重新启用。
func (s *LiveService) UpdateLiveSource(ctx context.Context, id int64, in LiveSourceInput) error {
	if in.State == nil {
		return fmt.Errorf("缺少 state 字段: %w", domain.ErrInvalidArgument)
	}
	e, err := in.validate()
	if err != nil {
		return err
	}
	e.Id = id
	if err := s.repo.Update(ctx, e); err != nil {
		return err
	}
	// URL 变更走新键即可，但名称/停用等也会影响公开语义 → 该源频道缓存全清，立即生效
	cache.DelByPattern(context.WithoutCancel(ctx), fmt.Sprintf(liveChanPatFmt, id))
	return nil
}

// ReorderLiveSources 管理端：按给定 id 顺序重写 sort（0,1,2…）。
//
// 重排只碰 sort 列，不动 kind / epg_url / 健康度；公开列表（ListEnabled）本来就是
// order by sort, id，写完下一次请求即生效，不用失效频道缓存。
func (s *LiveService) ReorderLiveSources(ctx context.Context, ids []int64) error {
	if len(ids) == 0 {
		return fmt.Errorf("排序列表不能为空: %w", domain.ErrInvalidArgument)
	}
	seen := make(map[int64]struct{}, len(ids))
	for _, id := range ids {
		if id <= 0 {
			return fmt.Errorf("非法源 id %d: %w", id, domain.ErrInvalidArgument)
		}
		if _, dup := seen[id]; dup {
			return fmt.Errorf("排序列表存在重复 id %d: %w", id, domain.ErrInvalidArgument)
		}
		seen[id] = struct{}{}
	}
	// 直播源是个位数条，逐条更新即可（批量 SQL 反而要拼 CASE WHEN，不值当）。
	// 不包事务：重排是幂等的全量重写，半途失败再点一次就好。
	for i, id := range ids {
		if err := s.repo.UpdateSort(ctx, id, i); err != nil {
			return err
		}
	}
	return nil
}

// DeleteLiveSource 管理端：删除直播源并清其频道缓存。
func (s *LiveService) DeleteLiveSource(ctx context.Context, id int64) error {
	if err := s.repo.Delete(ctx, id); err != nil {
		return err
	}
	if s.state != nil {
		_ = s.state.DeleteBySource(ctx, id) // 覆盖层级联清理(失败不影响源删除)
	}
	cache.DelByPattern(context.WithoutCancel(ctx), fmt.Sprintf(liveChanPatFmt, id))
	return nil
}

// ---- 频道覆盖层（管理端） ----

// LiveChannelManageView 后台频道视图。
//
// 名字必须拆成三个字段，否则「内置映射表」会被 UI 逐个固化进数据库：
//
//	DefaultName          内置表给出的默认中文名（空 = 无映射）
//	DisplayName          当前**生效**名 = DisplayNameOverride 非空 ? 覆盖值 : 默认名
//	DisplayNameOverride  **仅**人工写库的覆盖值（空 = 未覆盖）
//
// 为什么不能只给 DisplayName：前端隐藏开关是「整行回传」语义，若它回传生效名，
// 隐藏一次就把默认名写成了覆盖值 —— 此后改表对该频道不生效，且库里的快照只会
// 越积越多（线上 source 1 曾因此积到 90 条，见审查报告 2026-12-04）。
// 拆开后隐藏开关回传 DisplayNameOverride（未覆盖时为空串），整行覆盖不会产生固化。
type LiveChannelManageView struct {
	Name  string `json:"name"`
	Group string `json:"group"`
	URL   string `json:"url"`
	// TvgID 上游 EPG/译名标识（m3u 的 tvg-id，含 @画质 后缀）。
	// 下发给后台，供运维看到未映射频道时直接复制进 cnNamesByTvgID。
	TvgID               string `json:"tvgId,omitempty"`
	Hidden              bool   `json:"hidden"`
	IsCustom            bool   `json:"isCustom"`
	DefaultName         string `json:"defaultName,omitempty"`
	DisplayName         string `json:"displayName"`
	DisplayNameOverride string `json:"displayNameOverride"`
	// Mapped 该频道是否已不再是「待补中文名」。
	//
	// true = 有中文名（表命中 / 人工覆盖），或**有意保留英文**（境外台，见
	// live.cnKeepLatin）。false = 直播页上以英文原名出现，后台列入「未译名」待补。
	//
	// 把「有意保留英文」也算作 mapped 的原因：否则境外台会让「未译名 N」
	// 永远不归零，运维每次看后台都要重新判一遍「这是不是忘了补」。
	// 没有这个标记，上游新增频道后只能靠人扫列表发现英文名，
	// 而「上游新增」与「表漏了」无法区分（2026-12-04 积了 66 条就是如此）。
	Mapped   bool   `json:"mapped"`
	Alive    *bool  `json:"alive,omitempty"`
	CORS     *bool  `json:"cors,omitempty"`
	HealthAt *int64 `json:"healthAt,omitempty"`
}

// LiveChannelsManageResp 后台频道列表。
//
// FetchFailed 让「拉取失败」与「真的 0 频道」可区分：以前两者都是 channels=[],
// 后台只能显示空列表。置位时 channels 仍返回**可用部分**（自定义频道 + 上次解析的缓存），
// 由前端出「重试/查看缓存」。负缓存命中**不算**失败（那是「本次无数据」）。
type LiveChannelsManageResp struct {
	ID          int64                   `json:"id"`
	Name        string                  `json:"name"`
	Channels    []LiveChannelManageView `json:"channels"`
	FetchFailed bool                    `json:"fetchFailed,omitempty"`
}

// ListChannelsManage 后台：解析频道 + 覆盖层合并（含隐藏项, 供后台开关/改名）。
//
// 解析结果走 parseChannelsCached（30min 正 / 5min 负）；覆盖层每次实时查库叠加，
// 所以改 hidden/改名不需要等缓存过期（也不靠缓存）。
func (s *LiveService) ListChannelsManage(ctx context.Context, id int64) (LiveChannelsManageResp, error) {
	src, err := s.repo.Get(ctx, id)
	if err != nil {
		return LiveChannelsManageResp{}, err
	}

	// 先取原始频道（两条路都只产出「解析结果」，覆盖层在下面统一叠加）：
	//   - 咪咕源：频道来自频道树（migu:// 虚拟地址），不走 m3u 解析链路 ——
	//     以前没有这个分支，会把 vomsID 当 m3u 地址拉 → 必失败 → 后台只剩自定义频道。
	//   - m3u 源：走解析缓存。
	var raw []live.Channel
	fetchFailed := false
	if src.Kind == entity.LiveSourceKindMigu {
		views, merr := s.miguChannels(ctx, src) // 树缓存 + 退化守卫 + 失败回落旧值
		if merr != nil {
			return LiveChannelsManageResp{}, merr
		}
		raw = make([]live.Channel, 0, len(views))
		for i := range views {
			raw = append(raw, live.Channel{
				Name:  views[i].Name,
				Group: views[i].Group,
				Logo:  views[i].Logo,
				URL:   views[i].URL,
			})
		}
	} else {
		raw, err = s.parseChannelsCached(ctx, src)
		if err != nil {
			// 不把错误抛给前端：上游一个源站挂了不该让整个频道管理页报错。
			// 置位 FetchFailed，channels 仍返回自定义频道（用户手加的，与上游无关）。
			log.Printf("[live] source %d(%s) 解析失败(后台视图降级): %v", src.Id, src.Name, err)
			fetchFailed = true
			raw = nil
		}
	}

	states := map[string]entity.LiveChannelState{}
	if s.state != nil {
		list, err := s.state.ListBySource(ctx, id)
		if err == nil {
			for _, st := range list {
				states[st.URL] = st
			}
		}
	}
	out := make([]LiveChannelManageView, 0, len(raw)+len(states))
	for _, ch := range raw {
		st, has := states[ch.URL]
		v := LiveChannelManageView{Name: ch.Name, Group: ch.Group, URL: ch.URL}
		// 默认名（内置表）与人工覆盖分开下发，参见 DTO 注释。
		v.DefaultName = live.CNNameFor(ch.TvgID, ch.Name)
		v.DisplayName = v.DefaultName
		v.TvgID = ch.TvgID
		if has {
			v.Hidden = st.Hidden == entity.LiveChannelHidden
			v.IsCustom = st.IsCustom == entity.LiveChannelCustom
			v.DisplayNameOverride = st.DisplayName // 只填覆盖值，空 = 未覆盖
			if st.DisplayName != "" {
				v.DisplayName = st.DisplayName // 人工覆盖优先于内置表
			}
			if st.Name != "" {
				v.Name = st.Name
			}
			if st.GroupName != "" {
				v.Group = st.GroupName
			}
		}
		out = append(out, v)
	}
	// 派生字段：生效名非空 = 已有中文名（可能是表、也是人工覆盖），否则直播页显示英文原名。
	// 有意保留英文的频道不算待补 —— 否则境外台会让「未译名 N」永远不归零。
	// 上游原名本身就是中文的也不算待补：咪咕内置源的频道名是 `CCTV1综合` / `东方卫视`，
	// 既无 tvg-id 也不在表里 —— 只按「表命中 / 人工覆盖」判会把 120 个中文频道
	// 全列进「未译名」，发现机制自己造假信号。
	for i := range out {
		out[i].Mapped = out[i].DisplayName != "" ||
			live.IsLatinKept(out[i].TvgID) ||
			live.HasHan(out[i].Name)
	}
	// 自定义频道(解析集里没有的)追加
	for url, st := range states {
		if st.IsCustom != entity.LiveChannelCustom {
			continue
		}
		dup := false
		for _, v := range out {
			if v.URL == url {
				dup = true
				break
			}
		}
		if dup {
			continue
		}
		group := st.GroupName
		if group == "" {
			group = "自定义"
		}
		out = append(out, LiveChannelManageView{
			Name: st.Name, Group: group, URL: url,
			Hidden: st.Hidden == entity.LiveChannelHidden, IsCustom: true,
			DisplayName: st.Name, Mapped: true, // 自定义频道名是人工填的，不存在「未译」
		})
	}
	resp := LiveChannelsManageResp{ID: src.Id, Name: src.Name, Channels: out, FetchFailed: fetchFailed}
	s.attachHealthManage(ctx, id, resp.Channels)
	return resp, nil
}

// attachHealthManage 后台视图健康标记(复用公开 MGET 链路)。
func (s *LiveService) attachHealthManage(ctx context.Context, sourceID int64, chs []LiveChannelManageView) {
	if len(chs) == 0 {
		return
	}
	srcKey := cache.EpKeyOf(fmt.Sprintf("%d", sourceID))
	urlKeys := make([]string, len(chs))
	for i, ch := range chs {
		urlKeys[i] = cache.EpKeyOf(ch.URL)
	}
	raws, err := cache.LiveHealthGetAll(ctx, srcKey, urlKeys)
	if err != nil {
		return
	}
	for i, str := range raws {
		h, ok := parseLiveHealthRecord(str)
		if !ok {
			continue
		}
		a, c := h.Alive, h.CORS
		chs[i].Alive = &a
		chs[i].CORS = &c
		if h.At > 0 {
			at := h.At
			chs[i].HealthAt = &at
		}
	}
}

// fetchChannels 拉取并解析源 m3u：**纯回源，不碰任何缓存**，失败返回 error。
//
// 只有「必须以源站为准」的动作才直接调它：定时预热（warmOneChannelList）、
// 管理端手动刷新（RefreshSourceChannels）。后台读视图一律走 parseChannelsCached ——
// 否则「管理端点一下分组/翻一页」就是一次上游 8s 请求。
func (s *LiveService) fetchChannels(ctx context.Context, src *entity.LiveSource) ([]live.Channel, error) {
	text, err := s.client.Fetch(ctx, src.URL)
	if err != nil {
		return nil, err
	}
	return live.ParsePlaylist(text), nil
}

// parseChannelsCached 后台读解析结果（cache-aside：30min 正 / 5min 负）。
//
// 为什么不复用公开链路的 KeyLiveChannels：那边缓存的是**叠加覆盖层之后**的
// LiveChannelsResp（隐藏频道已被抹掉），而后台视图必须看到隐藏项才能开关/改名。
// 共用一份会把隐藏频道从后台列表里直接删掉。
//
// 负缓存命中返回 (nil, nil)：语义是「本次没有解析结果」，**不等于**拉取失败 ——
// 拉取失败（fetchChannels 的 err）不会写成负缓存，只会以 error 返回。
// 调用方据此区分两者（见 ListChannelsManage 的 FetchFailed）。
func (s *LiveService) parseChannelsCached(ctx context.Context, src *entity.LiveSource) ([]live.Channel, error) {
	key := cache.KeyLiveChannelsRaw(src.Id, cache.EpKeyOf(src.URL))
	chs, _, err := cache.GetOrLoadTTL(ctx, key, liveChannelsTTL, liveChannelsNegTTL,
		func(ctx context.Context) ([]live.Channel, bool, error) {
			fetched, ferr := s.fetchChannels(ctx, src)
			if ferr != nil {
				// 失败**不写缓存**：缓存里留着上次成功的解析结果，「查看缓存/重试」才有意义。
				return nil, false, ferr
			}
			return fetched, len(fetched) > 0, nil
		})
	if err != nil {
		return nil, err
	}
	return chs, nil
}

// LiveChannelInput 频道覆盖层写入（hidden/display_name 用于解析频道; name/group_name 用于自定义频道）。
type LiveChannelInput struct {
	SourceID    int64  `json:"sourceId"`
	URL         string `json:"url"`
	Name        string `json:"name"`
	GroupName   string `json:"groupName"`
	Hidden      *bool  `json:"hidden"`
	DisplayName string `json:"displayName"`
}

// UpsertChannelState 后台：写频道覆盖层（解析频道隐藏/改名; 自定义频道增改）。
func (s *LiveService) UpsertChannelState(ctx context.Context, in LiveChannelInput) error {
	url := strings.TrimSpace(in.URL)
	if in.SourceID <= 0 || url == "" {
		return fmt.Errorf("sourceId/url 必填: %w", domain.ErrInvalidArgument)
	}
	if len(url) > 1024 {
		return fmt.Errorf("频道地址过长: %w", domain.ErrInvalidArgument)
	}
	if _, err := s.repo.Get(ctx, in.SourceID); err != nil {
		return err
	}
	hidden := int8(entity.LiveChannelVisible)
	if in.Hidden != nil && *in.Hidden {
		hidden = entity.LiveChannelHidden
	}
	// 已有条目判断 is_custom 语义(解析频道上不覆盖 name/group_name 语义)
	existing, err := s.state.ListBySource(ctx, in.SourceID)
	if err != nil {
		return err
	}
	isCustom := int8(entity.LiveChannelParsed)
	for _, st := range existing {
		if st.URL == url && st.IsCustom == entity.LiveChannelCustom {
			isCustom = entity.LiveChannelCustom
		}
	}
	st := &entity.LiveChannelState{
		SourceId:    in.SourceID,
		URL:         url,
		Name:        strings.TrimSpace(in.Name),
		GroupName:   strings.TrimSpace(in.GroupName),
		Hidden:      hidden,
		DisplayName: strings.TrimSpace(in.DisplayName),
		IsCustom:    isCustom,
	}
	if st.Name == "" && isCustom == entity.LiveChannelCustom {
		return fmt.Errorf("自定义频道名称必填: %w", domain.ErrInvalidArgument)
	}
	if err := s.state.Upsert(ctx, st); err != nil {
		return err
	}
	s.invalidateChannelCache(ctx, in.SourceID)
	return nil
}

// DeleteChannel 后台：删除频道 —— 自定义条目物理删; 解析条目置 hidden（源重解析后覆盖层仍生效）。
func (s *LiveService) DeleteChannel(ctx context.Context, sourceID int64, url string) error {
	if sourceID <= 0 || strings.TrimSpace(url) == "" {
		return fmt.Errorf("sourceId/url 必填: %w", domain.ErrInvalidArgument)
	}
	isCustom := false
	existing, err := s.state.ListBySource(ctx, sourceID)
	if err == nil {
		for _, st := range existing {
			if st.URL == url && st.IsCustom == entity.LiveChannelCustom {
				isCustom = true
			}
		}
	}
	if isCustom {
		if err := s.state.Delete(ctx, sourceID, url); err != nil {
			return err
		}
	} else {
		if err := s.state.Upsert(ctx, &entity.LiveChannelState{
			SourceId: sourceID, URL: url, Hidden: entity.LiveChannelHidden,
		}); err != nil {
			return err
		}
	}
	s.invalidateChannelCache(ctx, sourceID)
	return nil
}

// invalidateChannelCache 清该源公开频道缓存(覆盖层变更立即生效)。
func (s *LiveService) invalidateChannelCache(ctx context.Context, sourceID int64) {
	cache.DelByPattern(context.WithoutCancel(ctx), fmt.Sprintf(liveChanPatFmt, sourceID))
}

// ---- 批量操作（管理端） ----

// LiveChannelBatchInput 批量隐藏/显示入参（一次请求处理多频道，避免前端逐条调用）。
type LiveChannelBatchInput struct {
	SourceID int64    `json:"sourceId"`
	URLs     []string `json:"urls"`
	Hidden   *bool    `json:"hidden"`
}

// SetChannelsHidden 批量置隐藏/显示（解析频道=覆盖层置位；自定义频道同样只置位，不物理删）。
// 单次请求内串行 upsert（保留既有 displayName/isCustom/名称），末尾统一失效该源缓存。
// 返回实际处理条数。
func (s *LiveService) SetChannelsHidden(ctx context.Context, in LiveChannelBatchInput) (int, error) {
	if in.SourceID <= 0 || len(in.URLs) == 0 || in.Hidden == nil {
		return 0, fmt.Errorf("sourceId/urls/hidden 必填: %w", domain.ErrInvalidArgument)
	}
	if _, err := s.repo.Get(ctx, in.SourceID); err != nil {
		return 0, err
	}
	existing, err := s.state.ListBySource(ctx, in.SourceID)
	if err != nil {
		return 0, err
	}
	prev := make(map[string]entity.LiveChannelState, len(existing))
	for _, st := range existing {
		prev[st.URL] = st
	}
	hidden := entity.LiveChannelVisible
	if *in.Hidden {
		hidden = entity.LiveChannelHidden
	}
	done := 0
	for _, raw := range in.URLs {
		url := strings.TrimSpace(raw)
		if url == "" {
			continue
		}
		st := &entity.LiveChannelState{SourceId: in.SourceID, URL: url, Hidden: hidden}
		if p, ok := prev[url]; ok { // 保留既有覆盖字段，避免整行覆盖丢数据
			st.Name, st.GroupName, st.DisplayName, st.IsCustom = p.Name, p.GroupName, p.DisplayName, p.IsCustom
		}
		if err := s.state.Upsert(ctx, st); err != nil {
			return done, err
		}
		done++
	}
	s.invalidateChannelCache(ctx, in.SourceID)
	return done, nil
}

// RefreshChannelsResult 按源重新拉取的汇总。
type RefreshChannelsResult struct {
	Total    int `json:"total"`    // 本次解析到的频道数
	Restored int `json:"restored"` // 因「内容有更新」而恢复显示的隐藏频道数
	// FetchFailed 本次回源失败（超时/不可达）。
	//
	// 为什需要它：失败与「源真的没有频道」以前都是 total=0 且 err=nil，
	// 前端只能提示「共 0 个频道」—— 用户以为是源空了，实际是拉取挂了。
	FetchFailed bool `json:"fetchFailed"`
}

// RefreshSourceChannels 按源重新拉取频道：重新抓取解析 m3u → 成功才清缓存 → 同步覆盖层。
// 「内容有更新才恢复显示」：对隐藏中的解析频道，若其解析出的名称/分组与上次记录不同，
// 视为内容已更新 → 取消隐藏；同时把本次解析值记为"上次值"供下次比对。
// （url 变化的频道天然恢复：覆盖层按 url 对齐，新 url 无覆盖 = 可见。）
// 第2轮评审改为"先抓后失效"：fetchChannels 与公开读共用 8s client，旧序"清缓存→再抓"
// 在 8~20s 才响应的慢源上会把原本可用的公开频道缓存刷成"回源失败→5min 负缓存空频道"。
func (s *LiveService) RefreshSourceChannels(ctx context.Context, sourceID int64) (RefreshChannelsResult, error) {
	src, err := s.repo.Get(ctx, sourceID)
	if err != nil {
		return RefreshChannelsResult{}, err
	}
	// 咪咕内置源：刷新 = 重拉频道树（不走 m3u 解析）
	if src.Kind == entity.LiveSourceKindMigu {
		return s.refreshMiguChannels(ctx, src)
	}
	fresh, ferr := s.fetchChannels(ctx, src)
	res := RefreshChannelsResult{}
	if ferr != nil {
		// 手动刷新必须回源；失败一律不动缓存（含管理端 raw 键），保留上一版继续服务。
		log.Printf("[live] source %d(%s) 重新拉取失败(保留现有缓存): %v", src.Id, src.Name, ferr)
		res.FetchFailed = true
		return res, nil
	}
	res.Total = len(fresh)
	if res.Total == 0 {
		// 抓到 0 频道的空表（ParsePlaylist 对空表返回 nil）→ 不动缓存：
		// 现有正缓存保留至 30min TTL 自然过期，
		// 管理端仍能看到 Total=0 的刷新结果。空表时覆盖层同步本就是空操作（byURL 为空
		// 全部 continue），提前返回不改变语义。
		return res, nil
	}
	s.invalidateChannelCache(ctx, sourceID) // 解析缓存与公开列表同前缀，一并失效→下次读即重新抓取

	states, err := s.state.ListBySource(ctx, sourceID)
	if err != nil {
		return res, err
	}
	byURL := make(map[string]live.Channel, len(fresh))
	for _, ch := range fresh {
		byURL[ch.URL] = ch
	}
	dirty := false
	for i := range states {
		st := &states[i]
		if st.IsCustom == entity.LiveChannelCustom {
			continue // 自定义频道不参与 m3u 同步
		}
		ch, ok := byURL[st.URL]
		if !ok {
			continue // 该 url 已下架：保留覆盖（隐藏态无害）
		}
		name, group := strings.TrimSpace(ch.Name), strings.TrimSpace(ch.Group)
		if st.Hidden == entity.LiveChannelHidden {
			// 上次已记录解析值且本次不同 → 内容有更新 → 恢复显示
			if (st.Name != "" || st.GroupName != "") && (st.Name != name || st.GroupName != group) {
				st.Hidden = entity.LiveChannelVisible
				res.Restored++
			}
		}
		if st.Name != name || st.GroupName != group {
			st.Name, st.GroupName = name, group // 记为"上次解析值"，供下次比对
			if err := s.state.Upsert(ctx, st); err != nil {
				return res, err
			}
			dirty = true
		} else if res.Restored > 0 && st.Hidden == entity.LiveChannelVisible && st.Name == name {
			if err := s.state.Upsert(ctx, st); err != nil {
				return res, err
			}
			dirty = true
		}
	}
	if dirty {
		s.invalidateChannelCache(ctx, sourceID)
	}
	return res, nil
}

// ---- 探源（管理端） ----

// ProbeResultView 单频道探源结果（管理端返回体）。
type ProbeResultView struct {
	URL   string `json:"url"`
	Name  string `json:"name"`
	Alive bool   `json:"alive"`
	CORS  bool   `json:"cors"`
}

// ProbeChannels 批量探源：并发探该源全部(可见)频道, 结果写 Redis(7d) 供公开列表/后台读取。
// origin 用于模拟浏览器跨域请求(响应头有无 ACAO 即 CORS 判据)。
// ResetSourceHealth 管理端"恢复"：清空失败计数与停用期（审查 I2）。
// 顺带失效该源的频道缓存，避免恢复后仍读到停用期的旧解析结果。
func (s *LiveService) ResetSourceHealth(ctx context.Context, id int64) error {
	if err := s.repo.ResetLiveSourceHealth(ctx, id); err != nil {
		return err
	}
	s.invalidateChannelCache(ctx, id)
	return nil
}

// ReprobeFailedSources 复探"曾失败过"的源（供任务中心定时任务调用）。
//
// 只探 fail_streak >= 1 的源：探源会并发探测该源全部频道地址，全量探代价高；
// 这些源在探源过程中会按结果自动记失败（继续退避）或清零（恢复）。
func (s *LiveService) ReprobeFailedSources(ctx context.Context, limit int) (int, int, error) {
	srcs, err := s.repo.ListNeedProbe(ctx, limit)
	if err != nil {
		return 0, 0, err
	}
	probed, recovered := 0, 0
	for _, src := range srcs {
		if ctx.Err() != nil {
			break
		}
		if src.Kind == entity.LiveSourceKindMigu {
			continue // 咪咕源不参与探源健康阶梯
		}
		if _, err := s.ProbeChannels(ctx, src.Id, ""); err != nil {
			log.Printf("[live] source %d 复探失败: %v", src.Id, err)
			continue
		}
		probed++
		if cur, err := s.repo.Get(ctx, src.Id); err == nil && cur.FailStreak == 0 {
			recovered++
		}
	}
	if probed > 0 {
		// 回传完成情况：走统一的台账摘要通道
		taskcenter.Note("live_reprobe", fmt.Sprintf("复探 %d 个源：恢复 %d", probed, recovered))
	}
	return probed, recovered, nil
}

func (s *LiveService) ProbeChannels(ctx context.Context, sourceID int64, origin string) ([]ProbeResultView, error) {
	src, err := s.repo.Get(ctx, sourceID)
	if err != nil {
		return nil, err
	}
	// 咪咕源必须跳过探源：migu:// 不是可请求地址，探了必然全挂 →
	// 一上线就被「阶梯停用」，把它当死源。健康度另用「频道树最近一次拉取」表达。
	if src.Kind == entity.LiveSourceKindMigu {
		return []ProbeResultView{}, nil
	}
	pub, err := s.LiveChannels(ctx, sourceID)
	if err != nil {
		return nil, err
	}
	if origin == "" {
		origin = "https://jerocine.art"
	}
	chs := pub.Channels
	results := make([]ProbeResultView, len(chs))
	sem := make(chan struct{}, liveProbeConcurrency)
	var wg sync.WaitGroup
	for i := range chs {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			r := live.ProbeChannel(ctx, s.probeHC, chs[idx].URL, origin)
			results[idx] = ProbeResultView{URL: chs[idx].URL, Name: chs[idx].Name, Alive: r.Alive, CORS: r.CORS}
		}(i)
	}
	wg.Wait()
	// 源级健康度阶梯停用（迁移 000078）：全部频道探不通 => 记一次失败（30min→24h→长期）；
	// 有任一存活 => 清零。判定口径与"用户能否看到可用频道"一致，避免误伤只是个别频道挂掉的源。
	aliveN := 0
	for _, r := range results {
		if r.Alive {
			aliveN++
		}
	}
	if len(results) == 0 {
		// 拉不到 m3u / 解析为空 —— 恰恰是最典型的死源，必须记一次失败（审查 I5）。
		// 否则它永远进不了 fail_streak>=1 的复探范围，阶梯与恢复都拿不到它。
		if until, err := s.repo.RecordLiveSourceFail(ctx, sourceID); err != nil {
			log.Printf("[live] source %d 空解析失败计数写入失败: %v", sourceID, err)
		} else {
			log.Printf("[live] source %d 未解析出任何频道，记一次失败，停用至 %d", sourceID, until)
		}
	} else if aliveN == 0 {
		// 全部频道探不通 => 记一次失败（30min→24h→长期）
		if until, err := s.repo.RecordLiveSourceFail(ctx, sourceID); err != nil {
			log.Printf("[live] source %d 失败计数写入失败: %v", sourceID, err)
		} else {
			log.Printf("[live] source %d 全部频道探不通，停用至 %d", sourceID, until)
		}
	} else {
		// 有任一存活 => 清零
		if err := s.repo.RecordLiveSourceSuccess(ctx, sourceID); err != nil {
			log.Printf("[live] source %d 健康计数清零失败: %v", sourceID, err)
		}
	}
	srcKey := cache.EpKeyOf(fmt.Sprintf("%d", sourceID))
	probedAt := time.Now().UnixMilli()
	for _, r := range results {
		b, _ := json.Marshal(liveHealthRecord{Alive: r.Alive, CORS: r.CORS, At: probedAt})
		if err := cache.LiveHealthSet(ctx, srcKey, cache.EpKeyOf(r.URL), string(b), liveHealthTTL); err != nil {
			log.Printf("[live] source %d 健康写入失败: %v", sourceID, err)
			break
		}
	}
	return results, nil
}

// LiveHealthReportItem 端侧探测上报的单频道结果。
type LiveHealthReportItem struct {
	URL   string `json:"url"`
	Alive bool   `json:"alive"`
	CORS  bool   `json:"cors"`
}

// LiveHealthReportInput 端侧探测结果上报请求（POST /manage/live-sources/:id/health）。
type LiveHealthReportInput struct {
	Results []LiveHealthReportItem `json:"results"`
}

// ReportChannelHealth 端侧探测结果上报：写 Redis 健康缓存（覆盖式，每频道只保留最新一条）。
//
// 为什么加它（2026-12-17）：探源已改为**端侧执行**（服务器无 IPv6 出口、跨境探测不准），
// 但端侧结果此前只在浏览器内存里，刷新即丢。上报存 Redis 后，任何一次频道/频道列表
// 加载都能经 attachHealth/attachHealthManage 拿到最新结果。
//
// **不做源级健康阶梯计数**（RecordLiveSourceFail/Success）：那是服务端探测的职责，
// 本地网络抖动（用户侧）不该把源停用 —— 只存频道级结果，不动源级状态。
func (s *LiveService) ReportChannelHealth(ctx context.Context, sourceID int64, in LiveHealthReportInput) (int, error) {
	src, err := s.repo.Get(ctx, sourceID)
	if err != nil {
		return 0, err
	}
	// 咪咕源跳过：频道是 migu:// 虚拟地址，端侧探测必得 alive=false（与 ProbeChannels 同口径）。
	if src.Kind == entity.LiveSourceKindMigu {
		return 0, nil
	}
	if len(in.Results) == 0 {
		return 0, nil
	}
	srcKey := cache.EpKeyOf(fmt.Sprintf("%d", sourceID))
	at := time.Now().UnixMilli()
	n := 0
	for _, r := range in.Results {
		// 只接受 http(s)：migu:// 等虚拟地址 / 空 URL 不入健康缓存。
		if !strings.HasPrefix(r.URL, "http://") && !strings.HasPrefix(r.URL, "https://") {
			continue
		}
		b, merr := json.Marshal(liveHealthRecord{Alive: r.Alive, CORS: r.CORS, At: at})
		if merr != nil {
			continue
		}
		if err := cache.LiveHealthSet(ctx, srcKey, cache.EpKeyOf(r.URL), string(b), liveHealthTTL); err != nil {
			return n, err
		}
		n++
	}
	return n, nil
}

// validate 输入校验：名称/地址必填，地址仅允许 http(s)（拉取客户端不支持其它协议）。
func (in LiveSourceInput) validate() (*entity.LiveSource, error) {
	name := strings.TrimSpace(in.Name)
	url := strings.TrimSpace(in.URL)
	if name == "" {
		return nil, fmt.Errorf("直播源名称不能为空: %w", domain.ErrInvalidArgument)
	}
	if len(name) > 64 {
		return nil, fmt.Errorf("直播源名称过长: %w", domain.ErrInvalidArgument)
	}
	kind := in.Kind
	if kind != entity.LiveSourceKindM3U && kind != entity.LiveSourceKindMigu {
		return nil, fmt.Errorf("非法源类型 %d: %w", kind, domain.ErrInvalidArgument)
	}
	if kind == entity.LiveSourceKindMigu {
		// 咪咕内置：URL 存 vomsID（可空 = 用默认根），**不能**做 http(s) 校验 ——
		// 否则选「咪咕」一保存就报错。
		if len(url) > 64 {
			return nil, fmt.Errorf("咪咕 vomsID 过长(≤64): %w", domain.ErrInvalidArgument)
		}
	} else {
		// 空地址必须单独报：整体覆盖接口漏传 kind 时（如管理端「启用/停用」只回传
		// state），咪咕源会落到这条 m3u 分支，报「仅支持 http(s)」会让人以为地址被改坏了。
		if url == "" {
			return nil, fmt.Errorf("直播源地址不能为空（咪咕源请把类型设为咪咕）: %w", domain.ErrInvalidArgument)
		}
		lu := strings.ToLower(url)
		if !strings.HasPrefix(lu, "http://") && !strings.HasPrefix(lu, "https://") {
			return nil, fmt.Errorf("直播源地址仅支持 http(s): %w", domain.ErrInvalidArgument)
		}
		if len(url) > 1024 {
			return nil, fmt.Errorf("直播源地址过长: %w", domain.ErrInvalidArgument)
		}
	}
	remark := strings.TrimSpace(in.Remark)
	if len([]rune(remark)) > 255 {
		return nil, fmt.Errorf("备注过长(≤255 字): %w", domain.ErrInvalidArgument)
	}
	state := entity.LiveSourceEnabled
	if in.State != nil {
		if *in.State != entity.LiveSourceEnabled && *in.State != entity.LiveSourceDisabled {
			return nil, fmt.Errorf("非法状态值 %d: %w", *in.State, domain.ErrInvalidArgument)
		}
		state = *in.State
	}
	// EPG 地址可空（不提供节目单）；填了就必须是 http(s)，与源地址同口径
	epgURL := strings.TrimSpace(in.EPGURL)
	if epgURL != "" {
		le := strings.ToLower(epgURL)
		if !strings.HasPrefix(le, "http://") && !strings.HasPrefix(le, "https://") {
			return nil, fmt.Errorf("EPG 地址仅支持 http(s): %w", domain.ErrInvalidArgument)
		}
		if len(epgURL) > 512 {
			return nil, fmt.Errorf("EPG 地址过长(≤512): %w", domain.ErrInvalidArgument)
		}
	}
	return &entity.LiveSource{
		Name:   name,
		URL:    url,
		Remark: remark,
		Sort:   in.Sort,
		State:  state,
		Kind:   kind,
		EPGURL: epgURL,
	}, nil
}
