package service

import (
	"context"
	"testing"

	"server/internal/domain/entity"
)

// ---- 管理端列表的节目单来源三态（epgSourceOf / LiveSourceManageView） ----
//
// 为什么要后端算：「跟随全局默认」取决于服务端环境变量 LIVE_EPG_DEFAULT_URL，
// 前端只能看到源的 epg_url 是否为空 —— 那样「跟随全局」与「已关闭回落」无法区分，
// 会把明明有节目单的源误报成「未配置」，引导管理员去补一个不必要的地址。

// 三态判定 + 与 epgURLFor 的一致性（同一事实的两种表达，不能互相矛盾）。
func TestEpgSourceOf_threeStates(t *testing.T) {
	cases := []struct {
		name      string
		epgURL    string
		defURL    string
		want      string
		wantHasEP bool // epgURLFor 是否给得出地址
	}{
		{"源自有地址（全局也开着）", "http://x/e.xml", "http://d/e.xml", "own", true},
		{"源自有地址（全局关着）", "http://x/e.xml", "", "own", true},
		{"跟随全局默认", "", "http://d/e.xml", "global", true},
		{"全局也关了 → 已关闭回落", "", "", "off", false},
		{"只有空白字符视同未配", "   ", "  ", "off", false},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			svc := &LiveService{epgDefaultURL: c.defURL}
			src := &entity.LiveSource{EPGURL: c.epgURL}
			if got := svc.epgSourceOf(src); got != c.want {
				t.Fatalf("epgSourceOf = %q, want %q", got, c.want)
			}
			// 一致性守卫：非 off 必须能给出地址，off 必须给不出 —— 否则前端标了
			// 「跟随全局默认」但实际接口返回空节目单，用户会以为功能坏了。
			gotHasEP := svc.epgURLFor(src) != ""
			if gotHasEP != c.wantHasEP {
				t.Fatalf("epgURLFor 有地址=%v, want %v（与 epgSourceOf=%q 不一致）",
					gotHasEP, c.wantHasEP, c.want)
			}
		})
	}
}

// nil 源与 nil 服务都不能 panic（管理端列表会遍历全部源，含异常数据）。
func TestEpgSourceOf_nilSafe(t *testing.T) {
	svc := &LiveService{epgDefaultURL: "http://d/e.xml"}
	if got := svc.epgSourceOf(nil); got != "global" {
		t.Fatalf("nil 源应回落到全局默认, got %q", got)
	}
	var nilSvc *LiveService
	if got := nilSvc.epgSourceOf(&entity.LiveSource{}); got != "off" {
		t.Fatalf("nil 服务应判 off, got %q", got)
	}
}

// 列表接口必须把三态**下发到每个源**，且保持实体字段完整（JSON 内联展开的契约）。
func TestListLiveSources_carriesEpgSource(t *testing.T) {
	repo := &fakeLiveSourceRepo{byID: map[int64]*entity.LiveSource{
		1: {Id: 1, Name: "源自配", EPGURL: "http://x/e.xml", State: entity.LiveSourceEnabled},
		2: {Id: 2, Name: "跟全局", State: entity.LiveSourceEnabled},
		3: {Id: 3, Name: "停用源", State: entity.LiveSourceDisabled},
	}}
	svc := NewLiveService(repo, nil, nil)
	svc.epgDefaultURL = "http://d/e.xml"

	list, err := svc.ListLiveSources(context.Background())
	if err != nil {
		t.Fatalf("ListLiveSources: %v", err)
	}
	if len(list) != 3 {
		t.Fatalf("want 3 源, got %d", len(list))
	}
	got := map[int64]string{}
	for _, v := range list {
		got[v.Id] = v.EPGSource
		// 实体字段必须一起带出（嵌入匿名字段 → 内联），漏了前端会读不到 name/state
		if v.Name == "" {
			t.Fatalf("源 %d 丢字段 Name（嵌入展开失效）", v.Id)
		}
	}
	want := map[int64]string{1: "own", 2: "global", 3: "global"}
	for id, w := range want {
		if got[id] != w {
			t.Fatalf("源 %d epgSource = %q, want %q", id, got[id], w)
		}
	}
}
