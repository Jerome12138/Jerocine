package service

import (
	"context"
	"strconv"
	"strings"

	"server/internal/domain"
	"server/internal/domain/entity"
)

// versionVisibleTo 灰度可见性判定（纯函数，便于单测）。
//
// <p>规则：`whitelist` 为空 → 全量可见；非空 → 仅名单内的**登录用户**可见。
// 名单存的是用户 ID 的字符串形式（管理端按逗号分隔录入，落库为 JSON 数组）。
func versionVisibleTo(v *entity.AppVersion, uid int64) bool {
	if v == nil || len(v.Whitelist) == 0 {
		return true
	}
	if uid <= 0 {
		return false
	}
	target := strconv.FormatInt(uid, 10)
	for _, w := range v.Whitelist {
		if strings.TrimSpace(w) == target {
			return true
		}
	}
	return false
}

// ShellPolicy 壳灰度策略（M4 Task 21）。实体上 json:"-"，只作为公开版本响应的**追加兄弟字段**出现。
type ShellPolicy struct {
	Default       string `json:"default"`       // auto / web / native
	NativePercent int    `json:"nativePercent"` // 0..100
}

// VersionInfo 是 /app/version/latest 的响应体：既有 AppVersion 字段保持**同级不变**，
// shellPolicy 只是追加字段。用包装而不是往 entity.AppVersion 加字段，因为该实体同时被
// 管理端与更新决策复用 —— 往里加字段等于让所有消费方被迫感知壳策略。
type VersionInfo struct {
	*entity.AppVersion
	ShellPolicy ShellPolicy `json:"shellPolicy"`
}

// shellPolicy 读库内壳策略并归一化；读不到或值非法一律按 auto + 0 兜底（公开面不能报错）。
// shellPolicyFrom 纯函数：把库内站点配置映射成归一化壳策略（非法值按 auto、百分数夹 0..100）。
// 抽成纯函数是为了可单测「两次不同来源不粘连」；生产读路径仍走 ShellPolicyView（含缓存）。
func shellPolicyFrom(cfg *entity.SiteConfig) ShellPolicy {
	out := ShellPolicy{Default: "auto", NativePercent: 0}
	if cfg == nil {
		return out
	}
	if d, ok := normalizeShellDefault(cfg.ShellDefault); ok {
		out.Default = d
	}
	p := cfg.ShellNativePercent
	if p < 0 {
		p = 0
	}
	if p > 100 {
		p = 100
	}
	out.NativePercent = p
	return out
}

// shellPolicy 读库内站点配置并映射（读不到一律 auto+0，公开面不报错）。
func (s *ConfigService) shellPolicy(ctx context.Context) ShellPolicy {
	cfg, err := s.SiteConfig(ctx)
	if err != nil {
		return ShellPolicy{Default: "auto", NativePercent: 0}
	}
	return shellPolicyFrom(cfg)
}

// ShellPolicyView 读接口用的视图（已归一化 + 夹值），管理端 GET /manage/shell-policy 直接返回它。
func (s *ConfigService) ShellPolicyView(ctx context.Context) ShellPolicy { return s.shellPolicy(ctx) }

// SetShellPolicy 写壳灰度策略（管理端 PUT /manage/shell-policy）。
// 归一化**只在这里一处**（复用 Task 20 的 normalizeShellDefault），不跨包复制规则；
// 落库走 SaveSite 的 Get→改→存，不新开 UpdateAll 直写，其它列靠它的逐列回填保住。
func (s *ManageService) SetShellPolicy(ctx context.Context, def string, nativePercent int) error {
	d, ok := normalizeShellDefault(def)
	if !ok {
		return domain.ErrInvalidArgument
	}
	if nativePercent < 0 {
		nativePercent = 0
	}
	if nativePercent > 100 {
		nativePercent = 100
	}
	cur, err := s.siteCfg.Get(ctx)
	if err != nil {
		return err
	}
	cur.ShellDefault = d
	cur.ShellNativePercent = nativePercent
	return s.SaveSite(ctx, cur)
}
