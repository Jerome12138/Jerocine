package taskcenter

import "testing"

// ---- 任务分组（GroupOf） ----
//
// 分组是任务注册时的固有属性，不是前端按 key 前缀猜出来的。这里的兜底尤其重要：
// 注册点分散在 task_defs.go / task_defs_live.go / 将来更多域文件，漏写 Group
// 只应该让任务落到「系统运维」，不能让它从列表里消失。

func TestGroupOf_declared(t *testing.T) {
	cases := []struct {
		group string
		want  string
	}{
		{GroupDouban, GroupDouban},
		{GroupLive, GroupLive},
		{GroupContent, GroupContent},
		{GroupCollect, GroupCollect},
		{GroupSystem, GroupSystem},
	}
	for _, c := range cases {
		if got := GroupOf(Def{Kind: KindBuiltin, Group: c.group}); got != c.want {
			t.Fatalf("declared group %q → %q, want %q", c.group, got, c.want)
		}
	}
}

func TestGroupOf_fallbackByKind(t *testing.T) {
	// 内置任务漏写 Group → system（不是消失）
	if got := GroupOf(Def{Kind: KindBuiltin}); got != GroupSystem {
		t.Fatalf("内置任务无 Group → %q, want %q", got, GroupSystem)
	}
	// 采集类无 Group → collect
	if got := GroupOf(Def{Kind: KindCollect}); got != GroupCollect {
		t.Fatalf("采集任务无 Group → %q, want %q", got, GroupCollect)
	}
	// 声明值优先于大类兜底（如采集类被显式归到 live 也是允许的）
	if got := GroupOf(Def{Kind: KindCollect, Group: GroupLive}); got != GroupLive {
		t.Fatalf("显式 Group 应优先, got %q", got)
	}
}
