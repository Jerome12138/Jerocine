package service

import (
	"context"
	"errors"
	"testing"

	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
)

// fakeSiteCfgRepo 测试用内存 site_config（弹幕配置注入）。
type fakeSiteCfgRepo struct {
	cfg *entity.SiteConfig
}

func (f *fakeSiteCfgRepo) Get(ctx context.Context) (*entity.SiteConfig, error) { return f.cfg, nil }
func (f *fakeSiteCfgRepo) Save(ctx context.Context, c *entity.SiteConfig) error {
	f.cfg = c
	return nil
}

// danmuSvc 构造"后台已启用弹幕"的 DanmuService。
// 后台配置默认关闭（danmu_enabled=0），用例必须显式开总开关。
// DanmuService 直读 site_config repo（不经 ConfigService 缓存），无 Redis 依赖。
func danmuSvc(url string) *DanmuService {
	repo := &fakeSiteCfgRepo{cfg: &entity.SiteConfig{DanmuEnabled: 1}}
	return NewDanmuService(nil, nil, repo)
}

func TestEpKeyOf(t *testing.T) {
	id := "seasonId=44847&aid=867288412&cid=1091578122"
	k := cache.EpKeyOf(id)
	if len(k) != 16 {
		t.Fatalf("EpKeyOf 长度 = %d, want 16", len(k))
	}
	if k2 := cache.EpKeyOf(id); k2 != k {
		t.Fatalf("EpKeyOf 不稳定: %s vs %s", k, k2)
	}
}

// TestSaveDanmuConfig 弹幕后台配置读写（manage 端点 service 层）：
// enabled 仅 0/1 + 落库读回。
func TestSaveDanmuConfig(t *testing.T) {
	setupCache(t)
	repo := &fakeSiteCfgRepo{cfg: &entity.SiteConfig{Id: 1}}
	m := &ManageService{siteCfg: repo}
	ctx := context.Background()

	v, err := m.GetDanmuConfig(ctx)
	if err != nil {
		t.Fatalf("GetDanmuConfig: %v", err)
	}
	if v.Enabled != 0 {
		t.Fatalf("默认应关: %+v", v)
	}

	for _, in := range []DanmuConfigInput{{Enabled: 2}, {Enabled: -1}} {
		if err := m.SaveDanmuConfig(ctx, in); !errors.Is(err, domain.ErrInvalidArgument) {
			t.Fatalf("SaveDanmuConfig(%+v) err = %v, want ErrInvalidArgument", in, err)
		}
	}
	if repo.cfg.DanmuEnabled != 0 {
		t.Fatalf("非法输入不得落库: %+v", repo.cfg)
	}

	if err := m.SaveDanmuConfig(ctx, DanmuConfigInput{Enabled: 1}); err != nil {
		t.Fatalf("SaveDanmuConfig: %v", err)
	}
	v, err = m.GetDanmuConfig(ctx)
	if err != nil {
		t.Fatalf("GetDanmuConfig: %v", err)
	}
	if v.Enabled != 1 {
		t.Fatalf("落库读回不一致: %+v", v)
	}
	if err := m.SaveDanmuConfig(ctx, DanmuConfigInput{Enabled: 0}); err != nil {
		t.Fatalf("SaveDanmuConfig(0): %v", err)
	}
	if repo.cfg.DanmuEnabled != 0 {
		t.Fatalf("关闭未落库: %+v", repo.cfg)
	}
}
