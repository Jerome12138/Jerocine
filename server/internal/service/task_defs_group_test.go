package service

import (
	"testing"

	"server/internal/taskcenter"
)

// ---- 分组守卫：所有内置任务必须落到已知分组 ----
//
// 为什么要有这条：任务注册分散在 FilmService / HotService / BackdropService /
// ManageService / YearVerifyService / LiveService 六个 TaskDefs() 里，新增任务时
// 忘写 Group 不会报错 —— 它会静默落到「系统运维」区，页面看起来像任务归错了类。
// 这里对**全部已注册任务**做一次穷举，把「漏写」变成红灯。

// knownGroups 前端 TC_GROUP_ORDER 认得的 group（多一个都要前端配合加文案）。
var knownGroups = map[string]bool{
	taskcenter.GroupDouban:  true,
	taskcenter.GroupLive:    true,
	taskcenter.GroupContent: true,
	taskcenter.GroupCollect: true,
	taskcenter.GroupSystem:  true,
}

func TestAllBuiltinTaskDefs_haveKnownGroup(t *testing.T) {
	// 只取 TaskDefs() 的静态输出，不需要真实仓储（这些方法不读 DB）
	defs := [][]taskcenter.Def{
		(&FilmService{}).TaskDefs(),
		(&HotService{}).TaskDefs(),
		(&BackdropService{}).TaskDefs(),
		(&ManageService{}).TaskDefs(),
		(&YearVerifyService{}).TaskDefs(),
		(&LiveService{}).TaskDefs(),
		(&TaskCenterService{}).ownTaskDefs(), // history_prune（Internal, 不展示但也要有分组）
	}
	total := 0
	for _, list := range defs {
		for _, d := range list {
			total++
			if d.Group == "" {
				t.Fatalf("任务 %q（%s）未声明 Group —— 会静默落到「系统运维」，请补 Group", d.Key, d.Name)
			}
			if !knownGroups[d.Group] {
				t.Fatalf("任务 %q 的分组 %q 不在已知集合内（前端没有对应文案）", d.Key, d.Group)
			}
		}
	}
	if total < 10 {
		t.Fatalf("只扫到 %d 个任务定义，疑似 TaskDefs() 未覆盖全部域", total)
	}
}

// 豆瓣与直播必须真的被拆出来（用户提的原始需求：这两类数量最多，最该独立成区）。
func TestBuiltinTaskDefs_doubanAndLiveSplit(t *testing.T) {
	byGroup := map[string]int{}
	for _, d := range (&FilmService{}).TaskDefs() {
		byGroup[d.Group]++
	}
	for _, d := range (&LiveService{}).TaskDefs() {
		byGroup[d.Group]++
	}
	if byGroup[taskcenter.GroupDouban] < 2 {
		t.Fatalf("豆瓣组应含评分同步 + 欠账补查, got %d", byGroup[taskcenter.GroupDouban])
	}
	if byGroup[taskcenter.GroupLive] < 3 {
		t.Fatalf("直播组应含复探/频道预热/咪咕树/EPG, got %d", byGroup[taskcenter.GroupLive])
	}
}
