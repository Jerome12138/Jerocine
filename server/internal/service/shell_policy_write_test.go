package service

import (
	"context"
	"errors"
	"testing"

	"server/internal/domain"
	"server/internal/domain/entity"
)

// TestSetShellPolicyRejectsInvalid 写接口：非 auto|web|native 一律拒绝，且不改库内值。
func TestSetShellPolicyRejectsInvalid(t *testing.T) {
	site := &entity.SiteConfig{Id: 1, SiteName: "s", ShellDefault: "web", ShellNativePercent: 10}
	m := &ManageService{siteCfg: &fakeSiteCfg{cfg: site}}
	err := m.SetShellPolicy(context.Background(), "bogus", 50)
	if !errors.Is(err, domain.ErrInvalidArgument) {
		t.Fatalf("非法值未被拒: err=%v", err)
	}
	if site.ShellDefault != "web" || site.ShellNativePercent != 10 {
		t.Fatalf("拒绝时仍改了库内值: %+v", site)
	}
}

// TestSetShellPolicyClampsAndPreservesOtherColumns 写接口：夹值到 0..100，
// 且走 SaveSite 的回填链后其它列不丢（走 UpdateAll 漏回填就会清零）。
func TestSetShellPolicyClampsAndPreservesOtherColumns(t *testing.T) {
	site := &entity.SiteConfig{
		Id: 1, SiteName: "site", Domain: "https://x.example",
		TmdbAPIKey: "tmdb-key", RegisterMode: RegisterModeApply, MailDailyQuota: 7,
		ShellDefault: "", ShellNativePercent: 0,
	}
	m := &ManageService{siteCfg: &fakeSiteCfg{cfg: site}}
	if err := m.SetShellPolicy(context.Background(), "native", 150); err != nil {
		t.Fatalf("save: %v", err)
	}
	if site.ShellDefault != "native" || site.ShellNativePercent != 100 {
		t.Fatalf("归一化/夹值不对: %+v", site)
	}
	if site.TmdbAPIKey != "tmdb-key" || site.RegisterMode != RegisterModeApply ||
		site.MailDailyQuota != 7 || site.SiteName != "site" {
		t.Fatalf("其它列被清零: %+v", site)
	}
}
