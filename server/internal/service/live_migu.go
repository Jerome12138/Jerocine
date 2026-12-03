package service

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"strings"
	"sync"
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
	// miguFetchConcurrency 分类并发拉取上限（8 个分类，别把上游打爆）。
	miguFetchConcurrency = 4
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

	fresh, err := s.refreshMiguTree(ctx, voms, key)
	if err != nil {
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

// fetchMiguTree 拉全量频道树：根节点取分类 → 逐分类取频道 → 归并去重。
func (s *LiveService) fetchMiguTree(ctx context.Context, voms string) (live.MiguTree, error) {
	rootURL := s.miguTreeURL(voms)
	body, err := s.client.Fetch(ctx, rootURL)
	if err != nil {
		return live.MiguTree{}, fmt.Errorf("根节点拉取失败: %w", err)
	}
	cats, err := live.ParseMiguCategories([]byte(body))
	if err != nil {
		return live.MiguTree{}, err
	}
	if len(cats) == 0 {
		return live.MiguTree{}, fmt.Errorf("频道树无分类")
	}

	byVoms := make(map[string][]live.MiguRaw, len(cats))
	var mu sync.Mutex
	sem := make(chan struct{}, miguFetchConcurrency)
	var wg sync.WaitGroup
	var firstErr error
	for _, c := range cats {
		wg.Add(1)
		go func(cat live.MiguCategory) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			if ctx.Err() != nil {
				return
			}
			raw, ferr := s.client.Fetch(ctx, s.miguTreeURL(cat.VomsID))
			if ferr != nil {
				mu.Lock()
				if firstErr == nil {
					firstErr = fmt.Errorf("分类 %s 拉取失败: %w", cat.Name, ferr)
				}
				mu.Unlock()
				return
			}
			chs, perr := live.ParseMiguChannels([]byte(raw))
			if perr != nil {
				mu.Lock()
				if firstErr == nil {
					firstErr = fmt.Errorf("分类 %s 解析失败: %w", cat.Name, perr)
				}
				mu.Unlock()
				return
			}
			mu.Lock()
			byVoms[cat.VomsID] = chs
			mu.Unlock()
		}(c)
	}
	wg.Wait()

	if len(byVoms) == 0 {
		if firstErr != nil {
			return live.MiguTree{}, firstErr
		}
		return live.MiguTree{}, fmt.Errorf("频道树所有分类均无数据")
	}
	if firstErr != nil {
		// 部分分类失败：仍用拿到的部分（可用性优先），但留痕便于排障
		log.Printf("[live] migu 频道树部分分类失败(其余照常): %v", firstErr)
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
			return RefreshChannelsResult{Total: len(old.Channels)}, nil
		}
		return RefreshChannelsResult{}, nil
	}
	if serr := cache.Set(ctx, key, miguTreeTTL, tree); serr != nil {
		return RefreshChannelsResult{}, serr
	}
	if err := s.syncMiguOverrides(ctx, src.Id, tree.Channels); err != nil {
		return RefreshChannelsResult{}, err
	}
	return RefreshChannelsResult{Total: len(tree.Channels)}, nil
}

// syncMiguOverrides 覆盖层同步：与 m3u 的 parseChannels 同步同口径 ——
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
