package live

import (
	"sync"
	"testing"
	"time"
)

func testTracker(cfg AnomalyConfig) *AnomalyTracker {
	return NewAnomalyTracker(cfg)
}

const (
	tSec = int64(1000)
)

// 窗口内不够阈值 → 不触发（避免把偶发的一次超时当故障）。
func TestAnomaly_belowThresholdNoFire(t *testing.T) {
	tr := testTracker(AnomalyConfig{})
	now := int64(0)
	for i := 0; i < 2; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			t.Fatalf("第 %d 次异常不该触发", i+1)
		}
		now += 10 * tSec
	}
}

// 达到阈值触发一次。
func TestAnomaly_firesAtThreshold(t *testing.T) {
	tr := testTracker(AnomalyConfig{})
	now := int64(0)
	var fired int
	for i := 0; i < 3; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			fired++
		}
		now += 10 * tSec
	}
	if fired != 1 {
		t.Fatalf("阈值 3 应恰好触发 1 次, got %d", fired)
	}
}

// 冷却期内继续异常也不再触发 —— 这是「别不断循环刷新」的第一道闸。
func TestAnomaly_cooldownBlocks(t *testing.T) {
	tr := testTracker(AnomalyConfig{})
	now := int64(0)
	for i := 0; i < 3; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}
	tr.Done(1, AnomalyChannels, false, now) // 自愈失败，仍在冷却

	// 冷却期内再堆 10 次异常
	fired := 0
	for i := 0; i < 10; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			fired++
		}
		now += 10 * tSec // 100 秒，仍在 5 分钟冷却内
	}
	if fired != 0 {
		t.Fatalf("冷却期内不该触发, got %d", fired)
	}
}

// 冷却结束后（若异常仍在持续）允许再触发一次。
func TestAnomaly_firesAgainAfterCooldown(t *testing.T) {
	tr := testTracker(AnomalyConfig{Cooldown: 60 * time.Second})
	now := int64(0)
	for i := 0; i < 3; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += 5 * tSec
	}
	tr.Done(1, AnomalyChannels, false, now)

	now += 61 * tSec // 过冷却
	fired := 0
	for i := 0; i < 3; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			fired++
		}
		now += 5 * tSec
	}
	if fired != 1 {
		t.Fatalf("冷却后应能再触发 1 次, got %d", fired)
	}
}

// 自愈进行中不再重复触发（防止并发请求各起一个 goroutine）。
func TestAnomaly_inflightBlocks(t *testing.T) {
	// 冷却刻意设得比本用例的时间跨度长：这里要验的是 inflight，不是冷却
	tr := testTracker(AnomalyConfig{Cooldown: 10 * time.Minute})
	now := int64(0)
	for i := 0; i < 3; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}

	// 不调 Done，直接继续观察：inflight 应该挡住（即使已经过了很久）
	fired := 0
	for i := 0; i < 5; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			fired++
		}
		now += 10 * tSec
	}
	if fired != 0 {
		t.Fatalf("inflight 期间不该再次触发, got %d", fired)
	}

	// Done 之后 inflight 释放；但仍处于冷却期，所以还不能触发
	tr.Done(1, AnomalyChannels, false, now)
	if tr.Observe(1, AnomalyChannels, now) {
		t.Fatal("冷却期内即便 inflight 已释放也不该触发")
	}
	if !tr.Cooling(1, AnomalyChannels, now) {
		t.Fatal("此时应处于冷却期")
	}
}

// 连续自愈失败达到上限 → 长退避：源真死了就别再刷了。
func TestAnomaly_backoffAfterRepeatedFailures(t *testing.T) {
	tr := testTracker(AnomalyConfig{
		Cooldown:       10 * time.Second,
		MaxFailedHeals: 3,
		Backoff:        30 * time.Minute,
	})
	now := int64(0)

	fireOnce := func() bool {
		fired := false
		for i := 0; i < 3; i++ {
			if tr.Observe(1, AnomalyChannels, now) {
				fired = true
			}
			now += tSec
		}
		return fired
	}

	// 前 3 次：自愈失败
	for i := 0; i < 3; i++ {
		if !fireOnce() {
			t.Fatalf("第 %d 轮应触发", i+1)
		}
		tr.Done(1, AnomalyChannels, false, now)
		now += 11 * tSec // 过短冷却
	}

	// 第 3 次失败后进入 30 分钟退避：这期间的异常都不得触发
	fired := 0
	for i := 0; i < 20; i++ {
		if tr.Observe(1, AnomalyChannels, now) {
			fired++
		}
		now += 10 * tSec // 累计 200 秒 < 30 分钟
	}
	if fired != 0 {
		t.Fatalf("长退避期内不该触发, got %d", fired)
	}
}

// 自愈成功后状态归零：之后偶发异常不会沿用旧的失败计数。
func TestAnomaly_successResetsFailureStreak(t *testing.T) {
	tr := testTracker(AnomalyConfig{Cooldown: 10 * time.Second, MaxFailedHeals: 2, Backoff: time.Hour})
	now := int64(0)
	fireOnce := func() bool {
		fired := false
		for i := 0; i < 3; i++ {
			if tr.Observe(1, AnomalyChannels, now) {
				fired = true
			}
			now += tSec
		}
		return fired
	}

	if !fireOnce() {
		t.Fatal("首轮应触发")
	}
	tr.Done(1, AnomalyChannels, false, now) // 失败 1 次（未达上限 2）
	now += 11 * tSec

	if !fireOnce() {
		t.Fatal("第二轮应触发")
	}
	tr.Done(1, AnomalyChannels, true, now) // 成功 → 归零
	now += 11 * tSec

	// 若失败计数没归零，这里会因达到 MaxFailedHeals=2 进入长退避而不触发
	if !fireOnce() {
		t.Fatal("成功后应恢复常规判定（应能再触发）")
	}
}

// 窗口外的旧异常不计入（否则「每 3 分钟一次」的偶发也会被当突发）。
func TestAnomaly_windowExpiry(t *testing.T) {
	tr := testTracker(AnomalyConfig{Window: 60 * time.Second})
	now := int64(0)
	tr.Observe(1, AnomalyChannels, now) // 第 1 次
	now += 61 * tSec                    // 滑出窗口
	tr.Observe(1, AnomalyChannels, now) // 第 2 次
	now += tSec
	if tr.Observe(1, AnomalyChannels, now) { // 第 3 次，但窗口内只有 2 次
		t.Fatal("窗口内只有 2 次，不该触发")
	}
}

// 不同源、不同数据面各自独立计数。
func TestAnomaly_isolatedBySourceAndKind(t *testing.T) {
	tr := testTracker(AnomalyConfig{})
	now := int64(0)
	// 源 1 的 channels 2 次 + 源 2 的 channels 1 次 —— 谁都不该触发
	tr.Observe(1, AnomalyChannels, now)
	tr.Observe(2, AnomalyChannels, now)
	now += tSec
	tr.Observe(1, AnomalyChannels, now)
	now += tSec
	if tr.Observe(1, AnomalyEPG, now) {
		t.Fatal("不同数据面不该互相凑数")
	}
	// 源 1 的 channels 第 3 次 → 触发
	if !tr.Observe(1, AnomalyChannels, now) {
		t.Fatal("源 1 channels 应触发")
	}
}

// 并发安全：多 goroutine 同时上报，只会有一次触发（-race 下也干净）。
func TestAnomaly_concurrentObserve(t *testing.T) {
	tr := testTracker(AnomalyConfig{})
	now := int64(0)
	var wg sync.WaitGroup
	var mu sync.Mutex
	fires := 0
	for i := 0; i < 32; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if tr.Observe(1, AnomalyChannels, now) {
				mu.Lock()
				fires++
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	if fires != 1 {
		t.Fatalf("并发上报只应触发一次, got %d", fires)
	}
}

// nil tracker 不得 panic（服务未装配时的安全降级）。
func TestAnomaly_nilSafe(t *testing.T) {
	var tr *AnomalyTracker
	if tr.Observe(1, AnomalyChannels, 0) {
		t.Fatal("nil tracker 不该触发")
	}
	tr.Done(1, AnomalyChannels, true, 0)
	if tr.Cooling(1, AnomalyChannels, 0) {
		t.Fatal("nil tracker 不该报冷却")
	}
}

// 冷却 / 退避期内**不累加** hits：否则持续失败的源（正是请求量最大的那类）
// 会把 hits 涨到「窗口内请求数」规模，而每次请求都要 O(n) 遍历一遍。
//
// 行为上可区分：旧实现会记住冷却期内的异常，冷却一过**第 1 次**就触发；
// 正确实现则要重新攒满阈值。这条用例专门钉住这个差别。
func TestAnomaly_cooldownDoesNotAccumulate(t *testing.T) {
	tr := testTracker(AnomalyConfig{Cooldown: 60 * time.Second})
	now := int64(0)
	for i := 0; i < 3; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}
	tr.Done(1, AnomalyChannels, false, now)

	// 冷却期内大量上报（旧实现会把这些全存进 hits）。
	// 注意循环次数必须**落在冷却窗口内**：触发点在 now=2s、冷却到 62s，
	// 这里只走到 53s，否则会越过冷却反而开始正常累加，用例就失去意义。
	for i := 0; i < 50; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}

	now += 61 * tSec // 过冷却
	if tr.Observe(1, AnomalyChannels, now) {
		t.Fatal("冷却期内的异常不应被累加（冷却一过立刻触发 = hits 没短路，请求路径会 O(n) 放大）")
	}
	now += tSec
	tr.Observe(1, AnomalyChannels, now)
	now += tSec
	if !tr.Observe(1, AnomalyChannels, now) {
		t.Fatal("重新攒够阈值应能触发")
	}
}

// inflight 期间同样不累加（自愈还没结束就攒一堆，结束后立刻再触发，等于没冷却）。
func TestAnomaly_inflightDoesNotAccumulate(t *testing.T) {
	tr := testTracker(AnomalyConfig{Cooldown: time.Second})
	now := int64(0)
	for i := 0; i < 3; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}
	// 不调 Done：inflight 保持
	for i := 0; i < 100; i++ {
		tr.Observe(1, AnomalyChannels, now)
		now += tSec
	}
	tr.Done(1, AnomalyChannels, true, now) // 自愈成功，冷却清零
	now += tSec
	if tr.Observe(1, AnomalyChannels, now) {
		t.Fatal("inflight 期间的异常不应被累加")
	}
}
