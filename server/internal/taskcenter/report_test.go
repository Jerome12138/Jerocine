package taskcenter

import "testing"

func TestNoteTakeOnce(t *testing.T) {
	Note("hot_refresh", "上榜 435 部")
	if got := TakeNote("hot_refresh"); got != "上榜 435 部" {
		t.Fatalf("取回摘要失败: %q", got)
	}
	if got := TakeNote("hot_refresh"); got != "" {
		t.Fatalf("摘要应被取走（一次性），got %q", got)
	}
	if got := TakeNote("nope"); got != "" {
		t.Fatalf("不存在的键应返回空, got %q", got)
	}
	Note("", "x")
	Note("k", "")
	if got := TakeNote("k"); got != "" {
		t.Fatalf("空值不应登记, got %q", got)
	}
}
