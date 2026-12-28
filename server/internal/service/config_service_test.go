package service

import (
	"encoding/json"
	"strings"
	"testing"

	"server/internal/domain/entity"
)

// TestSiteConfigCacheKeepsRuntimeColumns 站点配置走 Redis 缓存往返后，json:"-" 的运行参数列不能丢。
//
// 2026-12-28 实报：后台「单账号设备数上限」设成 10（库里也是 10），实际仍按默认 5 裁设备。
// 根因：ConfigService.SiteConfig 用 cache.GetOrLoad 把 entity.SiteConfig 直接 JSON 序列化 ——
// 这些运行参数列是 json:"-"（不能进公开 /config/site），JSON 往返后全是 0，
// 登录策略读取到的 maxDevices=0 就走默认 5（/app/version/latest 的 shellPolicy 同理变 auto/0）。
// 锁住：包装后的缓存载体往返保留这些列；回填后的实体再走公开 JSON 时仍不泄漏它们。
func TestSiteConfigCacheKeepsRuntimeColumns(t *testing.T) {
	in := &entity.SiteConfig{
		SiteName:               "x",
		AuthTokenTTLHours:      720,
		MaxDeviceLogin:         10,
		SpiderMaxGoroutine:     64,
		SpiderMasterMaxWorkers: 24,
		SpiderSlaveMaxWorkers:  16,
		ShellDefault:           "native",
		ShellNativePercent:     35,
	}
	raw, err := json.Marshal(wrapSiteConfigCache(in))
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	var got siteConfigCache
	if err := json.Unmarshal(raw, &got); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	out := got.unwrap()
	if out == nil {
		t.Fatal("unwrap 返回 nil")
	}
	if out.MaxDeviceLogin != 10 || out.AuthTokenTTLHours != 720 ||
		out.SpiderMaxGoroutine != 64 || out.SpiderMasterMaxWorkers != 24 || out.SpiderSlaveMaxWorkers != 16 ||
		out.ShellDefault != "native" || out.ShellNativePercent != 35 {
		t.Fatalf("缓存往返丢了运行参数列: %+v", *out)
	}
	if out.SiteName != "x" {
		t.Fatalf("普通列也应保留: %q", out.SiteName)
	}

	// 回填后的实体经公开 JSON（/config/site）依旧不泄漏这些列 —— 它们必须保持 json:"-"
	pub, err := json.Marshal(out)
	if err != nil {
		t.Fatalf("public marshal: %v", err)
	}
	for _, k := range []string{"maxDeviceLogin", "authTokenTtlHours", "spiderMaxGoroutine", "shellDefault", "shellNativePercent"} {
		if strings.Contains(string(pub), k) {
			t.Fatalf("公开 JSON 不应包含 %q", k)
		}
	}
}
