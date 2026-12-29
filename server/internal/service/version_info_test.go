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
		"changelog", "force", "whitelist", "createdAt", "md5",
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

// TestVersionVisibleToWhitelist 灰度白名单语义（2026-12-15 补上服务端零引用的 `whitelist`）。
//
// 规则只有两条，但两条都容易写反：**空名单 = 全量可见**；**非空名单 = 只有名单内的登录用户可见**。
// 写反的后果是"发版了但没人收到更新"（全员被灰）或"灰度直接全量"（验证目标落空）。
func TestVersionVisibleToWhitelist(t *testing.T) {
	withList := &entity.AppVersion{Whitelist: entity.StringSlice{"7", "9"}}
	empty := &entity.AppVersion{Whitelist: entity.StringSlice{}}

	if !versionVisibleTo(empty, 0) {
		t.Fatal("空名单必须对匿名用户也可见（日常发版就是这种）")
	}
	if !versionVisibleTo(empty, 42) {
		t.Fatal("空名单必须对登录用户可见")
	}
	if !versionVisibleTo(withList, 7) {
		t.Fatal("名单内用户必须可见")
	}
	if !versionVisibleTo(withList, 9) {
		t.Fatal("名单内用户必须可见（第二个）")
	}
	if versionVisibleTo(withList, 8) {
		t.Fatal("名单外用户必须不可见")
	}
	if versionVisibleTo(withList, 0) {
		t.Fatal("非空名单对匿名用户必须不可见 —— 否则灰度等于全量")
	}
	if !versionVisibleTo(nil, 0) {
		t.Fatal("nil 版本不该 panic，按可见处理（由上层兜底 v1.0）")
	}
	// 名单里存了空白也要容错：管理端手输可能带空格
	spaced := &entity.AppVersion{Whitelist: entity.StringSlice{" 7 "}}
	if !versionVisibleTo(spaced, 7) {
		t.Fatal("名单项的空白必须被忽略")
	}
}
