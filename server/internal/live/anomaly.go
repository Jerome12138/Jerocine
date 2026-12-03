package live

import (
	"sync"
	"time"
)

// AnomalyKind 异常所属的「数据面」——决定自愈时该刷新哪一份数据。
//
// 按面分开统计而不是「按源一锅算」：EPG 拉不到不代表频道列表有问题，
// 合并统计会让一次 EPG 抖动去白白重拉 m3u，反而给上游加压。
type AnomalyKind string

const (
	// AnomalyChannels m3u 频道列表（含解析出 0 频道）。
	AnomalyChannels AnomalyKind = "channels"
	// AnomalyEPG XMLTV 节目单。
	AnomalyEPG AnomalyKind = "epg"
	// AnomalyMiguTree 咪咕频道树。
	AnomalyMiguTree AnomalyKind = "migu_tree"
)

// AnomalyConfig 异常监控参数。
//
// 设计取向：**宁可多等一会儿，也不要陷入「坏源 → 无限刷新」的循环**。
// 上游真挂了的时候，任何自动重试都是纯成本，所以除了冷却还有一层「连续失败退避」。
type AnomalyConfig struct {
	// Window 统计窗口：只数窗口内的异常。
	Window time.Duration
	// Threshold 窗口内累计多少次异常算「短时多次异常」。
	Threshold int
	// Cooldown 触发自愈后的冷却：这段时间内同一个 (源, 面) 不再触发。
	Cooldown time.Duration
	// MaxFailedHeals 连续多少次自愈都失败后进入长退避。
	MaxFailedHeals int
	// Backoff 长退避时长。
	Backoff time.Duration
}

// DefaultAnomalyConfig 默认参数。
//
// 取值理由：
//   - 窗口 2 分钟 / 阈值 3：直播缓存本身有 5~10 分钟负缓存，太短的窗口里
//     同一次故障根本凑不满 3 次请求，监控等于不存在；2 分钟能让「多个用户
//     连着点进来」触发一次，又不至于把偶发的一次超时当故障。
//   - 冷却 5 分钟：与负缓存同量级，一次自愈失败后至少等一个负缓存周期。
//   - 连续 3 次自愈失败 → 退避 1 小时：源真死了就别再刷了。
func DefaultAnomalyConfig() AnomalyConfig {
	return AnomalyConfig{
		Window:         2 * time.Minute,
		Threshold:      3,
		Cooldown:       5 * time.Minute,
		MaxFailedHeals: 3,
		Backoff:        time.Hour,
	}
}

type anomalyKey struct {
	sourceID int64
	kind     AnomalyKind
}

type anomalyState struct {
	// hits 窗口内的异常时刻（毫秒），按时间升序。
	hits []int64
	// nextAllowedAt 早于此刻不再触发自愈（毫秒，0 = 无限制）。
	nextAllowedAt int64
	// failedStreak 连续自愈失败次数。
	failedStreak int
	// inflight 自愈中：避免同一状态重复起 goroutine。
	inflight bool
	// lastSeen 最近一次异常时刻，供过期清理。
	lastSeen int64
}

// AnomalyTracker 进程内的「异常突发 → 触发一次自愈」判定器。
//
// 纯内存、无外部依赖，重启即清零 —— 它保护的是「当下正在难受的用户」，
// 不需要跨重启的连续性。并发安全（请求路径会直接调 Observe）。
type AnomalyTracker struct {
	cfg AnomalyConfig

	mu     sync.Mutex
	states map[anomalyKey]*anomalyState
	// calls 用于低频触发过期清理，避免 map 随源数量无限增长。
	calls int
}

// NewAnomalyTracker 构造。cfg 里的 0 值字段按默认值补齐（测试常只想改一两个）。
func NewAnomalyTracker(cfg AnomalyConfig) *AnomalyTracker {
	def := DefaultAnomalyConfig()
	if cfg.Window <= 0 {
		cfg.Window = def.Window
	}
	if cfg.Threshold <= 0 {
		cfg.Threshold = def.Threshold
	}
	if cfg.Cooldown <= 0 {
		cfg.Cooldown = def.Cooldown
	}
	if cfg.MaxFailedHeals <= 0 {
		cfg.MaxFailedHeals = def.MaxFailedHeals
	}
	if cfg.Backoff <= 0 {
		cfg.Backoff = def.Backoff
	}
	return &AnomalyTracker{cfg: cfg, states: make(map[anomalyKey]*anomalyState)}
}

// Observe 记录一次异常，返回 true 表示「应立刻触发一次自愈刷新」。
//
// 只有同时满足才返回 true：窗口内积累够 Threshold 次、不在冷却/退避期、
// 当前没有正在跑的自愈。返回 true 后调用方必须择机调用 Done 释放 inflight，
// 否则该状态会被永久卡住。
func (t *AnomalyTracker) Observe(sourceID int64, kind AnomalyKind, nowMs int64) bool {
	if t == nil {
		return false
	}
	t.mu.Lock()
	defer t.mu.Unlock()

	t.sweepLocked(nowMs)

	k := anomalyKey{sourceID: sourceID, kind: kind}
	st := t.states[k]
	if st == nil {
		st = &anomalyState{}
		t.states[k] = st
	}
	st.lastSeen = nowMs

	// 只保留窗口内的异常时刻
	cut := nowMs - t.cfg.Window.Milliseconds()
	if len(st.hits) > 0 {
		kept := st.hits[:0]
		for _, h := range st.hits {
			if h >= cut {
				kept = append(kept, h)
			}
		}
		st.hits = kept
	}
	st.hits = append(st.hits, nowMs)

	if len(st.hits) < t.cfg.Threshold {
		return false
	}
	if st.inflight {
		return false
	}
	if nowMs < st.nextAllowedAt {
		return false // 冷却 / 长退避中：异常照数，但不再触发
	}

	st.inflight = true
	st.nextAllowedAt = nowMs + t.cfg.Cooldown.Milliseconds()
	// 已处理，清空计数重新积累 —— 否则冷却一过就会立刻用堆着的旧异常再触发一次。
	st.hits = nil
	return true
}

// Done 结束一次自愈，并据结果推进/重置状态。
//
// success=true：清零连续失败与冷却，之后重新按正常阈值判定。
// success=false：累计失败；达到 MaxFailedHeals 后把下次允许时间推到 Backoff 之后。
func (t *AnomalyTracker) Done(sourceID int64, kind AnomalyKind, success bool, nowMs int64) {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()

	st := t.states[anomalyKey{sourceID: sourceID, kind: kind}]
	if st == nil {
		return
	}
	st.inflight = false
	if success {
		st.failedStreak = 0
		st.nextAllowedAt = 0
		st.hits = nil
		return
	}
	st.failedStreak++
	if st.failedStreak >= t.cfg.MaxFailedHeals {
		st.nextAllowedAt = nowMs + t.cfg.Backoff.Milliseconds()
		st.hits = nil
	}
}

// Cooling 某状态是否处于冷却/退避期（只读诊断用）。
func (t *AnomalyTracker) Cooling(sourceID int64, kind AnomalyKind, nowMs int64) bool {
	if t == nil {
		return false
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	st := t.states[anomalyKey{sourceID: sourceID, kind: kind}]
	return st != nil && nowMs < st.nextAllowedAt
}

// sweepLocked 低频清理长期没动静的状态，避免 map 只增不减。
//
// 保留条件：最近还有异常，或正在自愈，或还在退避期。其余（早已平静且无欠账）
// 的条目直接丢弃 —— 它不携带任何后续需要的信息。
func (t *AnomalyTracker) sweepLocked(nowMs int64) {
	t.calls++
	if t.calls%512 != 0 {
		return
	}
	keepMs := t.cfg.Window.Milliseconds()
	if cooldown := t.cfg.Cooldown.Milliseconds(); cooldown > keepMs {
		keepMs = cooldown
	}
	if backoff := t.cfg.Backoff.Milliseconds(); backoff > keepMs {
		keepMs = backoff
	}
	keepMs *= 2
	for k, st := range t.states {
		if st.inflight {
			continue
		}
		if nowMs < st.nextAllowedAt {
			continue
		}
		if nowMs-st.lastSeen <= keepMs {
			continue
		}
		delete(t.states, k)
	}
}
