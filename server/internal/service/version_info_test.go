package service

import (
	"encoding/json"
	"testing"

	"server/internal/domain/entity"
)

// TestVersionInfoKeepsLegacyShape 向后兼容硬约束：/app/version/latest 既有字段名与层级一律不变，
// shellPolicy 只能是**追加的兄弟字段**。挂掉说明形状被改坏（老客户端升级检查会读不到字段）。
func TestVersionInfoKeepsLegacyShape(t *testing.T) {
	info := &VersionInfo{
		AppVersion: &entity.AppVersion{
			Id: 1, Channel: 0, VersionCode: 1137, VersionName: "1.1.0",
			ApkUrl: "https://x.example/a.apk", Changelog: "c", Force: false,
			Whitelist: entity.StringSlice{}, CreatedAt: 1,
		},
		ShellPolicy: ShellPolicy{Default: "auto", NativePercent: 0},
	}
	raw, err := json.Marshal(info)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	var top map[string]json.RawMessage
	if err := json.Unmarshal(raw, &top); err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	for _, k := range []string{
		"id", "channel", "versionCode", "versionName", "apkUrl",
		"changelog", "force", "whitelist", "createdAt",
	} {
		if _, ok := top[k]; !ok {
			t.Fatalf("既有字段丢失或层级被改: %s（实际顶层键: %v）", k, keys(top))
		}
	}
	sp, ok := top["shellPolicy"]
	if !ok {
		t.Fatalf("缺 shellPolicy（实际顶层键: %v）", keys(top))
	}
	var pol ShellPolicy
	if err := json.Unmarshal(sp, &pol); err != nil {
		t.Fatalf("shellPolicy 形状不对: %v", err)
	}
	if pol.Default != "auto" || pol.NativePercent != 0 {
		t.Fatalf("shellPolicy 默认值不对: %+v", pol)
	}
}

func keys(m map[string]json.RawMessage) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	return out
}
