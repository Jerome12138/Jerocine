package taskcenter

import (
	"errors"
	"sync"
	"time"
)

// 任务完成情况回传通道。
//
// 为什么不用 context：Run 的签名是 func(ctx) error，台账收尾发生在 Run 返回之后，
// 用 context 传值要改所有调用点；这里用"按 task_type 暂存一句摘要"，Run 里写、收尾时取走，
// 简单且不侵入既有签名。任务中心对同一任务有锁，不存在并发覆盖。
var notes sync.Map // taskType -> string

// Note 在 Run 实现里登记本次完成情况（如 "清理 2876 条"）。
func Note(taskType, msg string) {
	if taskType == "" || msg == "" {
		return
	}
	notes.Store(taskType, msg)
}

// TakeNote 取走并清空某个任务的摘要（收尾时调用），取不到返回空串。
func TakeNote(taskType string) string {
	if v, ok := notes.LoadAndDelete(taskType); ok {
		if s, _ := v.(string); s != "" {
			return s
		}
	}
	return ""
}

// CostLabel 台账里的耗时文案：亚秒级统一显示 ~0s（与前端 fmtDuration 同口径，
// 避免历史记录里出现"耗时 0s"这种看起来像没执行的写法）。
func CostLabel(d time.Duration) string {
	r := d.Round(time.Second)
	if r < time.Second {
		return "~0s"
	}
	return r.String()
}

// ErrAlreadyRunning 任务已有实例在跑（单飞锁未抢到）。
// 这是**预期内的冲突**而不是故障：调度器/manual 入口识别它后会记"跳过"，不进任务异常页。
var ErrAlreadyRunning = errors.New("任务已有实例在运行")
