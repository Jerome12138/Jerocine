package service

import (
	"context"
	"fmt"

	"server/internal/taskcenter"
)

// ---- 直播源复探（LiveService）----
//
// 只复探"曾失败过"的源（fail_streak >= 1）：探源会并发探测该源全部频道地址，
// 全量探代价高；失败过的源才需要阶梯退避的推进与恢复确认。
// 默认每日一次、**默认停用**（需要在任务中心手动启用），避免上线即产生探测流量。

func (s *LiveService) TaskDefs() []taskcenter.Def {
	return []taskcenter.Def{
		{
			Key: "builtin:live_reprobe", Kind: taskcenter.KindBuiltin, Type: "live_reprobe",
			Name: "直播源复探", Target: "曾失败过的直播源（fail_streak ≥ 1）",
			Detail:          "复探失败过的直播源：仍失败则继续阶梯退避（30 分钟→24 小时→长期），恢复则清零；单轮最多 50 个源。",
			DefaultSchedule: "daily:05:30", Enabled: false,
			Editable: editBasicFields, Caps: capsRun,
			Status: idleWithMessage("等待复探"),
			Run: func(ctx context.Context) error {
				if s == nil {
					return fmt.Errorf("直播服务未装配")
				}
				if _, _, err := s.ReprobeFailedSources(ctx, 50); err != nil {
					return err
				}
				return nil
			},
		},
	}
}
