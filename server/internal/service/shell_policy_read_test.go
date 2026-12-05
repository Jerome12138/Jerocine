package service

import (
	"testing"

	"server/internal/domain/entity"
)

// TestShellPolicyMappingIsNotSticky 读接口核心映射：两次不同来源必须各自得到自己的值，
// 证明不是「缓存住了旧值」。auto/0 → auto/0；换成 web/35 后 → web/35。
func TestShellPolicyMappingIsNotSticky(t *testing.T) {
	first := shellPolicyFrom(&entity.SiteConfig{ShellDefault: "", ShellNativePercent: 0})
	if first.Default != "auto" || first.NativePercent != 0 {
		t.Fatalf("首次映射不对: %+v", first)
	}
	second := shellPolicyFrom(&entity.SiteConfig{ShellDefault: "web", ShellNativePercent: 35})
	if second.Default != "web" || second.NativePercent != 35 {
		t.Fatalf("二次映射被首值粘连: %+v", second)
	}
	if first.Default != "auto" || first.NativePercent != 0 {
		t.Fatalf("二次读改坏了首值(共享状态): %+v", first)
	}
}
