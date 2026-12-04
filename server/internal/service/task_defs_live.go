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
			Key: "builtin:live_reprobe", Kind: taskcenter.KindBuiltin, Group: taskcenter.GroupLive, Type: "live_reprobe",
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
			// 频道列表预热（m3u）：GET 路是 cache-aside（30min TTL），过期后第一个访问者要
			// 承担一次完整抓取；坏源还会吃满 8s 超时。20min 一轮 < 30min TTL，
			// 保证用户基本不会撞上冷缓存（间隔若 ≥ TTL，这个任务就失去意义）。
			//
			// **默认停用**（2026-12-03 用户确认）：预热会持续对源站发起请求，属于
			// 「上线即产生外网流量」的口径反转，交给运维显式开启；关着只是回到
			// 「首个访问者承担抓取延迟」，功能不受影响。
			Key: "builtin:live_channels_refresh", Kind: taskcenter.KindBuiltin, Group: taskcenter.GroupLive, Type: "live_channels_refresh",
			Name: "直播频道列表预热", Target: "启用中的 m3u 直播源",
			Detail:          "定时拉取各直播源的 m3u 清单并刷新缓存（1 次请求/源，源之间按「接口间隔」让路）；咪咕源不走这里。失败/空表不动缓存。",
			DefaultSchedule: "every:20m", Enabled: false,
			DefaultIntervalMs: 500, MinIntervalMs: 100, IntervalLabel: "500ms/源",
			Editable: editAllFields, Caps: capsRun,
			Status: idleWithMessage("每 20 分钟预热"),
			Run: func(ctx context.Context) error {
				if s == nil {
					return fmt.Errorf("直播服务未装配")
				}
				res, err := s.RefreshChannelListsAll(ctx)
				if err != nil {
					return err
				}
				taskcenter.Note("live_channels_refresh", fmt.Sprintf(
					"预热 %d 个源：成功 %d，失败 %d，跳过 %d", res.Total, res.OK, res.Failed, res.Skipped))
				return nil
			},
		},
		{
			// 咪咕频道树预热：树是「根 + 8 分类」共 9 次上游请求，冷启动要好几秒。
			// 读时刷新阈值是 30min，所以 20min 一轮能保证榜单始终热着。
			Key: "builtin:migu_refresh", Kind: taskcenter.KindBuiltin, Group: taskcenter.GroupLive, Type: "migu_refresh",
			Name: "咪咕频道树预热", Target: "启用中的咪咕直播源",
			Detail:          "定时拉取咪咕频道树（根 + 各分类，分类之间按「接口间隔」让路，避免被判爬虫）；上游退化/失败时保留旧缓存。",
			DefaultSchedule: "every:20m", Enabled: false,
			DefaultIntervalMs: 300, MinIntervalMs: 50, IntervalLabel: "300ms/分类",
			Editable: editAllFields, Caps: capsRun,
			Status: idleWithMessage("每 20 分钟预热"),
			Run: func(ctx context.Context) error {
				if s == nil {
					return fmt.Errorf("直播服务未装配")
				}
				res, err := s.RefreshMiguTreeAll(ctx)
				if err != nil {
					return err
				}
				taskcenter.Note("migu_refresh", fmt.Sprintf(
					"预热 %d 个树：成功 %d，失败 %d，跳过 %d", res.Total, res.OK, res.Failed, res.Skipped))
				return nil
			},
		},
		{
			// EPG 节目单预热：GET 路是 cache-aside 按需加载，缓存 miss 时首个访问者要承担
			// 整份 XMLTV 的抓取+解析（实测全量 CN 明文 12~14s / gz ~3s）。日更 EPG 不能空窗，
			// 所以在低峰预热。**默认启用**（定时拉取是这套配置的目的）；若不想让服务器
			// 主动访问外部 EPG，可在任务中心关掉——关掉后只是回到「首个访问者付延迟」。
			Key: "builtin:epg_refresh", Kind: taskcenter.KindBuiltin, Group: taskcenter.GroupLive, Type: "epg_refresh",
			Name: "EPG 节目单刷新", Target: "已配置节目单地址的直播源",
			Detail:          "预热节目单缓存：只处理启用且配了 epg_url 的源；源之间按「接口间隔」让路；单源失败不影响其它源，且保留旧缓存（不写不删）。",
			DefaultSchedule: "daily:06:00", Enabled: false,
			DefaultIntervalMs: 1000, MinIntervalMs: 200, IntervalLabel: "1s/源",
			Editable: editAllFields, Caps: capsRun,
			Status: idleWithMessage("每天 06:00 刷新"),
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

// isLiveRefreshTask 判断是否「直播域预热任务」（执行前需注入接口间隔）。
func isLiveRefreshTask(taskType string) bool {
	switch taskType {
	case "live_channels_refresh", "migu_refresh", "epg_refresh":
		return true
	}
	return false
}
