package service

import (
	"context"
	"testing"

	"server/internal/domain/entity"
)

// ---- RecordPlayerSpeeds (安卓播放器源测速上报) ----

type fakeSpeedSampleRepo struct {
	inserted []entity.SourceSpeedSample
}

func (f *fakeSpeedSampleRepo) Insert(_ context.Context, samples []entity.SourceSpeedSample) error {
	f.inserted = append(f.inserted, samples...)
	return nil
}
func (f *fakeSpeedSampleRepo) P90Since(context.Context, int64) ([]entity.SourceSpeedP90, error) {
	return nil, nil
}
func (f *fakeSpeedSampleRepo) DominantResolutionSince(context.Context, int64) ([]entity.SourceSpeedResolution, error) {
	return nil, nil
}
func (f *fakeSpeedSampleRepo) DeleteBefore(context.Context, int64) (int64, error) { return 0, nil }

type fakeSpeedSources struct{ ids []string }

func (f *fakeSpeedSources) List(context.Context, bool) ([]entity.CollectSource, error) {
	out := make([]entity.CollectSource, 0, len(f.ids))
	for _, id := range f.ids {
		out = append(out, entity.CollectSource{Id: id})
	}
	return out, nil
}
func (f *fakeSpeedSources) Get(context.Context, string) (*entity.CollectSource, error) {
	return nil, nil
}
func (f *fakeSpeedSources) ExistsByUri(context.Context, string, string) (bool, error) {
	return false, nil
}
func (f *fakeSpeedSources) Upsert(context.Context, *entity.CollectSource) error { return nil }
func (f *fakeSpeedSources) Delete(context.Context, string) error                { return nil }

func TestRecordPlayerSpeedsFiltersUnknownAndBadValues(t *testing.T) {
	repo := &fakeSpeedSampleRepo{}
	svc := &ManageService{
		sources:      &fakeSpeedSources{ids: []string{"src_lz", "src_bf"}},
		speedSamples: repo,
	}
	err := svc.RecordPlayerSpeeds(context.Background(), []PlayerSpeedItem{
		{SourceId: "src_lz", Ok: true, ElapsedMs: 456, Resolution: "1920x1080"},
		{SourceId: "src_bf:bfzym3u8", Ok: false, ElapsedMs: 6000},         // 复合键「采集源id:playFrom」→ 归一成 src_bf
		{SourceId: "src_unknown", Ok: true, ElapsedMs: 100},               // 未知名单: 丢
		{SourceId: "src_lz", Ok: true, ElapsedMs: -1},                     // 负值: 丢
		{SourceId: "", Ok: true, ElapsedMs: 100},                          // 空 id: 丢
		{SourceId: "src_bf", Ok: true, ElapsedMs: 200, Resolution: "bad"}, // 非法分辨率 → 空串
	})
	if err != nil {
		t.Fatalf("RecordPlayerSpeeds: %v", err)
	}
	if len(repo.inserted) != 3 {
		t.Fatalf("inserted=%d, want 3 (only known ids with sane elapsed)", len(repo.inserted))
	}
	for _, s := range repo.inserted {
		if s.Kind != SpeedKindApp {
			t.Fatalf("kind=%q, want %q", s.Kind, SpeedKindApp)
		}
		if s.CreatedAt <= 0 {
			t.Fatal("createdAt must be set")
		}
	}
	if repo.inserted[0].SourceId != "src_lz" || repo.inserted[0].Resolution != "1920x1080" {
		t.Fatalf("row0 = %+v", repo.inserted[0])
	}
	// 复合键归一: src_bf:bfzym3u8 → src_bf
	if repo.inserted[1].SourceId != "src_bf" {
		t.Fatalf("composite id not canonicalized: %q", repo.inserted[1].SourceId)
	}
	if repo.inserted[2].Resolution != "" {
		t.Fatalf("bad resolution must be dropped, got %q", repo.inserted[2].Resolution)
	}
}

// ---- 质量档位 ----

func TestSourceTierOf(t *testing.T) {
	cases := []struct {
		name string
		p90  int64
		n    int
		res  string
		want string
	}{
		{"样本不足(4) → 未评", 800, 4, "1920x1080", SourceTierUnknown},
		{"P90<=2500 且 1080p → 优选", 1800, 5, "1920x1080", SourceTierPreferred},
		{"优选界限: 2500 刚好算优选", 2500, 8, "1920x1080", SourceTierPreferred},
		{"720p 也算优选(2026-12-25 用户口径: 720 以上就算)", 1200, 6, "1280x720", SourceTierPreferred},
		{"720p 但 P90 不够快 → 普通", 3000, 6, "1280x720", SourceTierNormal},
		{"分辨率未知 → 不评优选(普通)", 1200, 6, "", SourceTierNormal},
		{"P90 偏慢 → 普通", 3500, 10, "1920x1080", SourceTierNormal},
		{"P90>5000(追不上实时) → 较差", 7000, 10, "1920x1080", SourceTierPoor},
		{"较差界限: 5000 整仍算普通(未超实时临界)", 5000, 10, "1920x1080", SourceTierNormal},
		{"P90 刚过实时临界 5001 → 较差", 5001, 10, "1920x1080", SourceTierPoor},
		{"分辨率<480p → 较差", 900, 10, "640x360", SourceTierPoor},
		{"实测 1080x608 → 普通(不低于480)", 900, 10, "1080x608", SourceTierNormal},

		{"p90<=0 → 未评", 0, 10, "1920x1080", SourceTierUnknown},
	}
	for _, c := range cases {
		if got := sourceTierOf(c.p90, c.n, c.res); got != c.want {
			t.Errorf("%s: sourceTierOf(%d,%d,%q)=%q, want %q", c.name, c.p90, c.n, c.res, got, c.want)
		}
	}
}

func TestResolutionHeight(t *testing.T) {
	if h := resolutionHeight("1920x1080"); h != 1080 {
		t.Fatalf("h=%d", h)
	}
	if h := resolutionHeight("bad"); h != 0 {
		t.Fatalf("bad → %d", h)
	}
	if h := resolutionHeight("1280x"); h != 0 {
		t.Fatalf("trailing x → %d", h)
	}
}

// TestListHealthFillsTierAndResolution 健康列表面板映射 主要分辨率 + 档位。
func TestListHealthFillsTierAndResolution(t *testing.T) {
	repo := &p90Repo{
		p90: []entity.SourceSpeedP90{{SourceId: "src_a", P90Ms: 1800, Samples: 12}},
		res: []entity.SourceSpeedResolution{{SourceId: "src_a", Resolution: "1920x1080"}},
	}
	svc := &ManageService{
		sources:      &fakeSpeedSources{ids: []string{"src_a", "src_b"}},
		speedSamples: repo,
	}
	views, err := svc.ListHealth(context.Background())
	if err != nil {
		t.Fatalf("ListHealth: %v", err)
	}
	if views[0].DominantResolution != "1920x1080" {
		t.Fatalf("dominantResolution=%q", views[0].DominantResolution)
	}
	if views[0].Tier != SourceTierPreferred {
		t.Fatalf("tier=%q, want preferred", views[0].Tier)
	}
	if views[1].Tier != SourceTierUnknown || views[1].DominantResolution != "" {
		t.Fatalf("src_b unknown: tier=%q res=%q", views[1].Tier, views[1].DominantResolution)
	}
	// SourceMetaMap 同口径（tier + 主分辨率）
	m := svc.SourceMetaMap(context.Background())
	if m["src_a"].Tier != SourceTierPreferred {
		t.Fatalf("meta map src_a tier=%q", m["src_a"].Tier)
	}
	if m["src_a"].Resolution != "1920x1080" {
		t.Fatalf("meta map src_a resolution=%q", m["src_a"].Resolution)
	}
}

// fakeLabelSources 返回带标签的采集源（验证 SourceMetaMap 的 label 来自 collect_source）。
type fakeLabelSources struct{ list []entity.CollectSource }

func (f *fakeLabelSources) List(context.Context, bool) ([]entity.CollectSource, error) {
	return f.list, nil
}
func (f *fakeLabelSources) Get(context.Context, string) (*entity.CollectSource, error) { return nil, nil }
func (f *fakeLabelSources) ExistsByUri(context.Context, string, string) (bool, error) {
	return false, nil
}
func (f *fakeLabelSources) Upsert(context.Context, *entity.CollectSource) error { return nil }
func (f *fakeLabelSources) Delete(context.Context, string) error                { return nil }

// TestSourceMetaMapIncludesLabel 公开 sources[].label 的数据来源: 标签取自 collect_source,
// 没有播放侧样本的源也要带 label; tier / 分辨率仍只在有样本时出现（无样本不挂）。
func TestSourceMetaMapIncludesLabel(t *testing.T) {
	repo := &p90Repo{p90: []entity.SourceSpeedP90{{SourceId: "src_a", P90Ms: 1200, Samples: 9}}}
	svc := &ManageService{
		sources: &fakeLabelSources{list: []entity.CollectSource{
			{Id: "src_a", Name: "A", Label: "播放快/高清"},
			{Id: "src_b", Name: "B", Label: "高清"},
			{Id: "src_c", Name: "C"}, // 未填标签
		}},
		speedSamples: repo,
	}
	m := svc.SourceMetaMap(context.Background())
	if m["src_a"].Label != "播放快/高清" {
		t.Fatalf("src_a label=%q", m["src_a"].Label)
	}
	if m["src_a"].Tier == "" {
		t.Fatal("src_a 有样本应挂 tier")
	}
	if m["src_b"].Label != "高清" {
		t.Fatalf("src_b 无样本也要有 label: %+v", m["src_b"])
	}
	if m["src_b"].Tier != "" || m["src_b"].Resolution != "" {
		t.Fatalf("src_b 无样本不应挂 tier/分辨率: %+v", m["src_b"])
	}
	if _, ok := m["src_c"]; ok {
		t.Fatalf("无标签无样本的源不应进表: %+v", m["src_c"])
	}
}

// TestListHealthFillsP90 健康列表面板把仓储算好的 P90 映射到对应源。
func TestListHealthFillsP90(t *testing.T) {
	repo := &p90Repo{p90: []entity.SourceSpeedP90{
		{SourceId: "src_a", P90Ms: 980, Samples: 12},
	}}
	svc := &ManageService{
		sources:      &fakeSpeedSources{ids: []string{"src_a", "src_b"}},
		speedSamples: repo,
	}
	views, err := svc.ListHealth(context.Background())
	if err != nil {
		t.Fatalf("ListHealth: %v", err)
	}
	if len(views) != 2 {
		t.Fatalf("views=%d, want 2", len(views))
	}
	if views[0].P90Ms != 980 || views[0].P90Samples != 12 {
		t.Fatalf("src_a p90=%d samples=%d, want 980/12", views[0].P90Ms, views[0].P90Samples)
	}
	if views[1].P90Ms != 0 || views[1].P90Samples != 0 {
		t.Fatalf("src_b no samples → p90 must be 0/0, got %d/%d", views[1].P90Ms, views[1].P90Samples)
	}
}

type p90Repo struct {
	fakeSpeedSampleRepo
	p90 []entity.SourceSpeedP90
	res []entity.SourceSpeedResolution
}

func (p *p90Repo) P90Since(context.Context, int64) ([]entity.SourceSpeedP90, error) {
	return p.p90, nil
}

func (p *p90Repo) DominantResolutionSince(context.Context, int64) ([]entity.SourceSpeedResolution, error) {
	return p.res, nil
}
