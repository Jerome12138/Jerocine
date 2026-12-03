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
		{
			// EPG 节目单预热：GET 路是 cache-aside 按需加载，缓存 miss 时首个访问者要承担
			// 整份 XMLTV 的抓取+解析（实测全量 CN 明文 12~14s / gz ~3s）。日更 EPG 不能空窗，
			// 所以在低峰预热。默认停用：上线即拉外部 EPG 是不可控外网行为。
			Key: "builtin:epg_refresh", Kind: taskcenter.KindBuiltin, Type: "epg_refresh",
			Name: "EPG 节目单刷新", Target: "已配置节目单地址的直播源",
			Detail:          "预热节目单缓存：只处理启用且配了 epg_url 的源；单源失败不影响其它源，且保留旧缓存（不写不删）。默认停用。",
			DefaultSchedule: "daily:06:00", Enabled: false,
			Editable: editBasicFields, Caps: capsRun,
			Status: idleWithMessage("每天 06:00 刷新（默认停用）"),
			Run: func(ctx context.Context) error {
				if s == nil {
					return fmt.Errorf("直播服务未装配")
				}
				res, err := s.RefreshEPGAll(ctx)
				if err != nil {
					return err
				}
				taskcenter.Note("epg_refresh",
					fmt.Sprintf("刷新 %d 个源：成功 %d，失败 %d", res.Total, res.OK, res.Failed))
				return nil
			},
		},
	}
}
