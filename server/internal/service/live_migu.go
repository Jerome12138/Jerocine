package service

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"strings"
	"time"

	"server/internal/cache"
	"server/internal/domain/entity"
	"server/internal/live"
)

// 咪咕内置源的频道树（FLV 阶段 1）。
//
// 与 m3u 源的关键差异（方案 §4.2/§4.3）：
//   - 频道不在 m3u 里，要调上游「频道树」接口拉；
//   - 频道 URL 是虚拟地址 migu://<pid>?f=flv，真实地址由**端侧**签名取流（阶段 2）；
//   - 因此**不参与探源/健康阶梯**（服务器探 migu:// 必挂，一上来就会被停用）。
const (
	// miguRefreshAfter 刷新阈值：读时判断 fetchedAt，不靠缓存 TTL 到期。
	miguRefreshAfter = 30 * time.Minute
	// miguTreeTTL 缓存保留时长：远大于刷新阈值 —— 刷新失败时旧值仍可兜底。
	miguTreeTTL = 7 * 24 * time.Hour
	// miguFailCooldown 刷新失败后的负缓存时长：这期间的请求不再回源。
	// 一次刷新是 9 次上游调用，抖动时不能每个请求都跑一遍。
	// 取 60s（而非分钟级）：够挡住抖动风暴，又不至于恢复后长时间看不到新频道。
	miguFailCooldown = 60 * time.Second
	// 分类拉取改为「顺序 + 间隔」（见 fetchMiguTree）：
	// 并发 8 次/秒对同一 host 极易被判爬虫，间隔由任务配置注入。
)

// miguChannels 取咪咕源频道列表（stale-while-revalidate）。
//
// 语义：缓存够新就直接用；过期则刷新，**刷新失败回落到旧值**（否则上游一抖动
// 频道列表整个消失，用户会以为源挂了）。从未成功过时返回空列表（前端提示暂无频道）。
func (s *LiveService) miguChannels(ctx context.Context, src *entity.LiveSource) ([]LiveChannelView, error) {
	voms := strings.TrimSpace(src.URL)
	if voms == "" {
		voms = live.MiguDefaultVomsID
	}
	key := cache.KeyLiveMiguTree(voms)
	tree, ok := cache.Get[live.MiguTree](ctx, key)
	nowMs := time.Now().UnixMilli()

	if ok && nowMs-tree.FetchedAt < miguRefreshAfter.Milliseconds() {
		return miguViews(tree.Channels), nil
	}

	// 失败负缓存期内：不再回源，直接按「有旧值用旧值 / 没旧值给空」回落。
	// 放在刷新之前，才真正省掉那 9 次上游调用。
	//
	// ⚠ 但**仍要上报异常**：上报的是「用户此刻看不到频道」这个事实，与「要不要回源」
	// 是两件事。若这里一并短路，异常计数永远到不了阈值 —— 自愈再也不会触发，
	// 异常监控就成了摆设（这正是加负缓存时最容易踩的坑）。
	failKey := cache.KeyLiveMiguFail(voms)
	if _, cooling := cache.Get[int64](ctx, failKey); cooling {
		s.noteAnomaly(src.Id, live.AnomalyMiguTree)
		if ok && len(tree.Channels) > 0 {
			return miguViews(tree.Channels), nil
		}
		return nil, nil
	}

	fresh, err := s.refreshMiguTree(ctx, voms, key)
	if err != nil {
		s.noteAnomaly(src.Id, live.AnomalyMiguTree) // 频道树拉不到/退化（可能已回落旧值）
		// 写失败标记：60s 内的请求直接回落，不再各自跑一遍「根 + 8 分类」。
		if serr := cache.Set(ctx, failKey, miguFailCooldown, nowMs); serr != nil {
			log.Printf("[live] migu 失败标记写入失败(不影响本次回落): %v", serr)
		}
		if ok && len(tree.Channels) > 0 {
			ageMin := (nowMs - tree.FetchedAt) / 60_000
			log.Printf("[live] migu 频道树刷新失败，回落 %d 分钟前的缓存: %v", ageMin, err)
			return miguViews(tree.Channels), nil
		}
		// 没有旧值：不是错误，返回空（前端显示「该源暂无可用频道」）
		log.Printf("[live] migu 频道树首次拉取失败（返回空列表）: %v", err)
		return nil, nil
	}
	return miguViews(fresh.Channels), nil
}

// refreshMiguTree 单飞刷新并写缓存。
func (s *LiveService) refreshMiguTree(ctx context.Context, voms, key string) (live.MiguTree, error) {
	// singleflight：并发请求只让一个去打上游（频道树是 8 个分类 × 1 次请求）。
	//
	// ⚠️ 结果**必须通过 Flight 的返回值传出**，不能用闭包外变量旁路：
	// 旁路只对「抢到执行权」的那个 goroutine 有效，等锁的那些调用方会拿到零值
	// → 表现为「并发时偶尔整列频道空白」，且日志里一切正常，极难排查。
	data, found, err := cache.Flight(key, func() (string, bool, error) {
		tree, ferr := s.fetchMiguTree(ctx, voms)
		if ferr != nil {
			return "", false, ferr
		}
		b, merr := json.Marshal(tree)
		if merr != nil {
			return "", false, merr
		}
		if serr := cache.Set(ctx, key, miguTreeTTL, tree); serr != nil {
			log.Printf("[live] migu 频道树写缓存失败(不影响本次返回): %v", serr)
		}
		return string(b), true, nil
	})
	if err != nil {
		return live.MiguTree{}, err
	}
	if !found || data == "" {
		return live.MiguTree{}, fmt.Errorf("频道树刷新无结果")
	}
	var out live.MiguTree
	if jerr := json.Unmarshal([]byte(data), &out); jerr != nil {
		return live.MiguTree{}, fmt.Errorf("频道树结果解码失败: %w", jerr)
	}
	return out, nil
}

// fetchMiguCategories 取分类清单：先试配置/传入的入口，退化就按 MiguBootstrapVomsIDs 轮询。
//
// 为什么不能只认一个入口：2026-12-03 实测老入口（原「央视」节点）被咪咕冻结成占位，
// 它只回 1 个分类，于是「只拉那 1 个分类」自然只剩 1 个假频道。退化判定放在**分类数**上
// （健康响应 12 个分类、占位响应 1 个），比等最后看频道总数更早、更省请求。
func (s *LiveService) fetchMiguCategories(ctx context.Context, voms string) ([]live.MiguCategory, error) {
	entries := s.miguEntries
	if len(entries) == 0 {
		entries = live.MiguBootstrapVomsIDs
	}
	tried := make(map[string]struct{}, len(entries)+1)
	cands := make([]string, 0, len(entries)+1)
	for _, v := range append([]string{voms}, entries...) {
		v = strings.TrimSpace(v)
		if v == "" {
			continue
		}
		if _, dup := tried[v]; dup {
			continue
		}
		tried[v] = struct{}{}
		cands = append(cands, v)
	}
	if len(cands) == 0 {
		return nil, fmt.Errorf("频道树无可用入口")
	}

	var lastErr error
	for i, v := range cands {
		if i > 0 && !s.pauseBetween(ctx, "migu_refresh") {
			break // ctx 已取消
		}
		body, err := s.client.Fetch(ctx, s.miguTreeURL(v))
		if err != nil {
			lastErr = fmt.Errorf("入口 %s 拉取失败: %w", v, err)
			continue
		}
		cats, perr := live.ParseMiguCategories([]byte(body))
		if perr != nil {
			lastErr = fmt.Errorf("入口 %s 解析失败: %w", v, perr)
			continue
		}
		if len(cats) < live.MiguMinRootCategories {
			// 入口被冻结：回的是占位分类表（通常只有 1 个分类），换下一个候选
			lastErr = fmt.Errorf("入口 %s 分类退化(%d 个分类)", v, len(cats))
			continue
		}
		return cats, nil
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("频道树无分类")
	}
	return nil, lastErr
}

// fetchMiguTree 拉全量频道树：根节点取分类 → 逐分类取频道 → 归并去重。
func (s *LiveService) fetchMiguTree(ctx context.Context, voms string) (live.MiguTree, error) {
	cats, err := s.fetchMiguCategories(ctx, voms)
	if err != nil {
		return live.MiguTree{}, fmt.Errorf("根节点拉取失败: %w", err)
	}

	byVoms := make(map[string][]live.MiguRaw, len(cats))
	var firstErr error
	// 分类**顺序**拉取 + 每次之间等间隔（而不是并发打满）。
	// 频道树是 9 次上游请求（根 + 8 分类），并发虽然快，但一秒内对同一 host
	// 连打 8 次很容易被判成爬虫（部分源站直接封 IP）。间隔由任务中心按
	// 「接口间隔」注入（默认 300ms），8 个分类多花 ~2.4s，对后台预热无所谓。
	for _, c := range cats {
		if ctx.Err() != nil {
			break
		}
		if !s.pauseBetween(ctx, "migu_refresh") {
			break
		}
		raw, ferr := s.client.Fetch(ctx, s.miguTreeURL(c.VomsID))
		if ferr != nil {
			if firstErr == nil {
				firstErr = fmt.Errorf("分类 %s 拉取失败: %w", c.Name, ferr)
			}
			continue
		}
		chs, perr := live.ParseMiguChannels([]byte(raw))
		if perr != nil {
			if firstErr == nil {
				firstErr = fmt.Errorf("分类 %s 解析失败: %w", c.Name, perr)
			}
			continue
		}
		byVoms[c.VomsID] = chs
	}

	chs := live.BuildMiguChannels(cats, byVoms, true)
	if live.IsDegenerateMiguTree(chs) {
		// 退化守卫：上游降级时会回「1 分类 1 频道」这种形状，绝不能拿它覆盖已有列表
		return live.MiguTree{}, fmt.Errorf("频道树疑似退化(%d 个频道)，按失败处理", len(chs))
	}
	return live.MiguTree{FetchedAt: time.Now().UnixMilli(), Channels: chs}, nil
}

// miguTreeBaseDefault 咪咕频道树默认基地址（末尾带 /）。
const miguTreeBaseDefault = "https://program-sc.miguvideo.com/live/v2/tv-data/"

// miguTreeURL 频道树地址。基地址是字段，测试可指向 httptest。
func (s *LiveService) miguTreeURL(vomsID string) string {
	base := s.miguBase
	if base == "" {
		base = miguTreeBaseDefault
	}
	return base + vomsID
}

// miguViews 转公开视图。
func miguViews(chs []live.MiguChannel) []LiveChannelView {
	out := make([]LiveChannelView, 0, len(chs))
	for _, c := range chs {
		out = append(out, LiveChannelView{
			Name:  c.Name,
			Group: c.Group,
			Logo:  c.Logo,
			URL:   c.URL,
		})
	}
	return out
}

// RefreshMiguSource 管理端「刷新频道」：清树缓存后重拉。
func (s *LiveService) refreshMiguChannels(ctx context.Context, src *entity.LiveSource) (RefreshChannelsResult, error) {
	voms := strings.TrimSpace(src.URL)
	if voms == "" {
		voms = live.MiguDefaultVomsID
	}
	key := cache.KeyLiveMiguTree(voms)
	tree, err := s.fetchMiguTree(ctx, voms)
	if err != nil {
		// 失败不动缓存（与 m3u 刷新同口径：空/失败都不覆盖现有列表）
		log.Printf("[live] migu 源 %d 刷新失败(保留旧缓存): %v", src.Id, err)
		if old, ok := cache.Get[live.MiguTree](ctx, key); ok {
			// 带上旧值的 Total 供前端展示当前可用数，同时标记失败让文案不说「共 N 个」
			return RefreshChannelsResult{Total: len(old.Channels), FetchFailed: true}, nil
		}
		return RefreshChannelsResult{FetchFailed: true}, nil
	}
	if serr := cache.Set(ctx, key, miguTreeTTL, tree); serr != nil {
		return RefreshChannelsResult{}, serr
	}
	if err := s.syncMiguOverrides(ctx, src.Id, tree.Channels); err != nil {
		return RefreshChannelsResult{}, err
	}
	return RefreshChannelsResult{Total: len(tree.Channels)}, nil
}

// syncMiguOverrides 覆盖层同步：与 m3u 的 fetchChannels 同步同口径 ——
// 用 (source_id, url) 键比对上次解析值，内容变了且此前被隐藏则恢复显示。
// URL 里含 pid，重同步后键稳定，所以「隐藏/改名」不会因刷新而丢失。
func (s *LiveService) syncMiguOverrides(ctx context.Context, sourceID int64, chs []live.MiguChannel) error {
	if s.state == nil {
		return nil
	}
	states, err := s.state.ListBySource(ctx, sourceID)
	if err != nil {
		return err
	}
	byURL := make(map[string]live.MiguChannel, len(chs))
	for _, ch := range chs {
		byURL[ch.URL] = ch
	}
	for i := range states {
		st := &states[i]
		if st.IsCustom == entity.LiveChannelCustom {
			continue
		}
		ch, ok := byURL[st.URL]
		if !ok {
			continue
		}
		name, group := strings.TrimSpace(ch.Name), strings.TrimSpace(ch.Group)
		if st.Hidden == entity.LiveChannelHidden &&
			(st.Name != "" || st.GroupName != "") && (st.Name != name || st.GroupName != group) {
			st.Hidden = entity.LiveChannelVisible
		}
		if st.Name != name || st.GroupName != group {
			st.Name, st.GroupName = name, group
			if err := s.state.Upsert(ctx, st); err != nil {
				return err
			}
		}
	}
	return nil
}

// refreshMiguTreeOne 刷新单个咪咕源的频道树缓存（自愈用）。
// 失败/退化一律不写，旧缓存继续服务。
func (s *LiveService) refreshMiguTreeOne(ctx context.Context, src *entity.LiveSource) bool {
	voms := strings.TrimSpace(src.URL)
	if voms == "" {
		voms = live.MiguDefaultVomsID
	}
	tree, err := s.fetchMiguTree(ctx, voms)
	if err != nil {
		return false
	}
	if serr := cache.Set(ctx, cache.KeyLiveMiguTree(voms), miguTreeTTL, tree); serr != nil {
		log.Printf("[live] 咪咕频道树写缓存失败: %v", serr)
		return false
	}
	return true
}
