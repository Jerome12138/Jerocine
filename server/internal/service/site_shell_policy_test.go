package service

import (
	"context"
	"testing"

	"server/internal/domain/entity"
)

// TestSaveSitePreservesShellPolicy 壳默认策略（shell_default / shell_native_percent）不在
// 「站点信息」表单里，实体上是 json:"-"。落库是 UpdateAll upsert ⇒ SaveSite 必须逐列回填库内现值，
// 否则用户改一次站点名就会把灰度策略清零（回落到 100% auto，等于静默关掉灰度）。
func TestSaveSitePreservesShellPolicy(t *testing.T) {
	setupCache(t)
	site := &entity.SiteConfig{
		Id: 1, SiteName: "old", Domain: "https://x.example",
		ShellDefault:       "native",
		ShellNativePercent: 30,
	}
	m := &ManageService{siteCfg: &fakeSiteCfg{cfg: site}}

	in := &entity.SiteConfig{SiteName: "new", Domain: "https://x.example", Logo: "l"}
	if err := m.SaveSite(context.Background(), in); err != nil {
		t.Fatalf("save: %v", err)
	}
	if site.SiteName != "new" {
		t.Fatalf("表单字段未落库: %+v", site)
	}
	if site.ShellDefault != "native" {
		t.Fatalf("shell_default 被清零: %q", site.ShellDefault)
	}
	if site.ShellNativePercent != 30 {
		t.Fatalf("shell_native_percent 被清零: %d", site.ShellNativePercent)
	}
}

// TestNormalizeShellDefault 壳默认策略归一化：空串按 auto（历史行都是空串），
// 只接受 auto|web|native，其余一律拒绝（不静默兜底成 auto，否则写错值永远发现不了）。
func TestNormalizeShellDefault(t *testing.T) {
	cases := []struct {
		in      string
		want    string
		wantOK  bool
	}{
		{"", "auto", true},
		{"auto", "auto", true},
		{"web", "web", true},
		{"native", "native", true},
		{"AUTO", "", false},
		{"bogus", "", false},
	}
	for _, c := range cases {
		got, ok := normalizeShellDefault(c.in)
		if got != c.want || ok != c.wantOK {
			t.Fatalf("normalizeShellDefault(%q) = (%q,%v), want (%q,%v)", c.in, got, ok, c.want, c.wantOK)
		}
	}
}