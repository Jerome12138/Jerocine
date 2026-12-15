package handler

import "testing"

// TestWantsRelated 详情接口 `?related=` 的语义（2026-12-15 详情页两步加载）。
//
// 方向不能反：**只有显式 "0" 才跳过推荐**。web 端调 `GET /films/:mid` 时不带该参数，
// 若改成"必须 related=1 才算推荐"，web 的相关推荐会静默变成空列表 —— 这类回归不会报错、
// 只会"推荐突然没了"，所以用用例把缺省行为钉死。
func TestWantsRelated(t *testing.T) {
	cases := []struct {
		query string
		want  bool
		why   string
	}{
		{"", true, "缺省必须算推荐（web 端调用不带该参数）"},
		{"1", true, "显式 1 = 算推荐"},
		{"true", true, "非 0 的任意值都算（宽容解析，避免拼错参数导致推荐消失）"},
		{"0", false, "端侧两步加载：主信息跳过推荐计算"},
	}
	for _, c := range cases {
		if got := wantsRelated(c.query); got != c.want {
			t.Fatalf("wantsRelated(%q) = %v, 期望 %v（%s）", c.query, got, c.want, c.why)
		}
	}
}
