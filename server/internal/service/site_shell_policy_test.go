package service

import (
	"context"
	"errors"
	"testing"

	"server/internal/domain/entity"
	"server/internal/domain/repository"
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
		in     string
		want   string
		wantOK bool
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

// failingGetSiteCfg 模拟「读库失败」：Get 返回错误，Save 只记账不落库。
type failingGetSiteCfg struct {
	repository.SiteConfigRepository
	saved int
}

func (f *failingGetSiteCfg) Get(context.Context) (*entity.SiteConfig, error) {
	return nil, errors.New("read failed")
}

func (f *failingGetSiteCfg) Save(_ context.Context, _ *entity.SiteConfig) error {
	f.saved++
	return nil
}

// TestSaveSiteFailsClosedWhenCurrentRowUnreadable 读不到现值时必须 fail-closed。
// SaveSite 是 UpdateAll upsert，回填全靠「先读后写」；若 Get 失败还照旧落库，
// 那么不由「站点信息」表单维护的列（TMDB 凭据、SMTP 密码、注册模式、采集并发、
// 直播开关、壳灰度策略）会被一次零值覆盖，且没有任何提示 —— 用户只是改了个站名。
func TestSaveSiteFailsClosedWhenCurrentRowUnreadable(t *testing.T) {
	setupCache(t)
	repo := &failingGetSiteCfg{}
	m := &ManageService{siteCfg: repo}
	in := &entity.SiteConfig{SiteName: "new", Domain: "https://x.example"}
	if err := m.SaveSite(context.Background(), in); err == nil {
		t.Fatal("读不到现值时必须返回错误：否则 UpdateAll 会把独立维护的列零值覆盖")
	}
	if repo.saved != 0 {
		t.Fatalf("读不到现值时不得落库，实际落库 %d 次", repo.saved)
	}
}
