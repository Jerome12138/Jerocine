package service

import (
	"context"
	"testing"

	"server/internal/domain/entity"
)

// TestSaveSiteAdminDefaultTheme 站点级「后台默认主题」(000082) 的保存语义：
//   - 缺省（空串 —— 没刷新的旧前端 / PWA 缓存的老 JS 不带这个字段）= 沿用库内现值，不能把已配好的 light 冲回 dark；
//   - 显式给 light / dark 就按给的落库；
//   - 其它任意串回退 dark（防脏值落库）。
func TestSaveSiteAdminDefaultTheme(t *testing.T) {
	cases := []struct {
		name string
		cur  string // 库内现值
		in   string // 本次提交（"" = 字段缺省）
		want string
	}{
		{"缺省沿用现值(light)", "light", "", "light"},
		{"缺省沿用现值(dark)", "dark", "", "dark"},
		{"缺省且库内为空 → dark", "", "", "dark"},
		{"显式 light", "dark", "light", "light"},
		{"显式 dark", "light", "dark", "dark"},
		{"非法值回退 dark", "light", "purple", "dark"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			setupCache(t)
			site := &entity.SiteConfig{Id: 1, SiteName: "old", AdminDefaultTheme: c.cur}
			m := &ManageService{siteCfg: &fakeSiteCfg{cfg: site}}
			in := &entity.SiteConfig{SiteName: "new", AdminDefaultTheme: c.in}
			if err := m.SaveSite(context.Background(), in); err != nil {
				t.Fatalf("save: %v", err)
			}
			if site.AdminDefaultTheme != c.want {
				t.Fatalf("admin_default_theme = %q, want %q (cur=%q in=%q)", site.AdminDefaultTheme, c.want, c.cur, c.in)
			}
			if site.SiteName != "new" {
				t.Fatalf("表单字段未落库: %+v", site)
			}
		})
	}
}