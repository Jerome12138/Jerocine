package service

import (
	"context"

	"server/internal/domain/entity"
)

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
func (s *ConfigService) shellPolicy(ctx context.Context) ShellPolicy {
	out := ShellPolicy{Default: "auto", NativePercent: 0}
	cfg, err := s.SiteConfig(ctx)
	if err != nil || cfg == nil {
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
