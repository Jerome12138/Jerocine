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
		{SourceId: "src_lz", Ok: true, ElapsedMs: 456},
		{SourceId: "src_bf", Ok: false, ElapsedMs: 6000},
		{SourceId: "src_unknown", Ok: true, ElapsedMs: 100}, // 未知名单: 丢
		{SourceId: "src_lz", Ok: true, ElapsedMs: -1},       // 负值: 丢
		{SourceId: "", Ok: true, ElapsedMs: 100},            // 空 id: 丢
	})
	if err != nil {
		t.Fatalf("RecordPlayerSpeeds: %v", err)
	}
	if len(repo.inserted) != 2 {
		t.Fatalf("inserted=%d, want 2 (only known ids with sane elapsed)", len(repo.inserted))
	}
	for _, s := range repo.inserted {
		if s.Kind != SpeedKindApp {
			t.Fatalf("kind=%q, want %q", s.Kind, SpeedKindApp)
		}
		if s.CreatedAt <= 0 {
			t.Fatal("createdAt must be set")
		}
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
}

func (p *p90Repo) P90Since(context.Context, int64) ([]entity.SourceSpeedP90, error) {
	return p.p90, nil
}
