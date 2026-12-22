package service

import (
	"context"
	"testing"
	"time"

	"server/internal/domain/repository"
)

// fakeTrends 只实现 DailyPV/DailyErrors（其余走内嵌 nil 接口）。
type fakeTrends struct {
	repository.TelemetryRepository
	pv     []repository.DayCount
	errs   []repository.DayCount
	gotPv  int64
	gotErr int64
}

func (f *fakeTrends) DailyPV(_ context.Context, sinceUnix int64) ([]repository.DayCount, error) {
	f.gotPv = sinceUnix
	return f.pv, nil
}
func (f *fakeTrends) DailyErrors(_ context.Context, sinceUnix int64) ([]repository.DayCount, error) {
	f.gotErr = sinceUnix
	return f.errs, nil
}

func TestFillDayCounts(t *testing.T) {
	now := time.Now()
	today := now.Format("2006-01-02")
	yest := now.AddDate(0, 0, -1).Format("2006-01-02")
	pts := []repository.DayCount{
		{Date: yest, Count: 3},
		{Date: today, Count: 5},
	}
	out := fillDayCounts(pts, 4)
	if len(out) != 4 {
		t.Fatalf("want 4 points, got %d", len(out))
	}
	if out[2].Date != yest || out[2].Count != 3 {
		t.Fatalf("yesterday bucket wrong: %+v", out[2])
	}
	if out[3].Date != today || out[3].Count != 5 {
		t.Fatalf("today bucket wrong: %+v", out[3])
	}
	if out[0].Count != 0 || out[1].Count != 0 {
		t.Fatalf("missing days should be 0: %+v", out[:2])
	}
	// 旧→新升序
	for i := 1; i < len(out); i++ {
		if out[i].Date <= out[i-1].Date {
			t.Fatalf("not ascending: %v then %v", out[i-1].Date, out[i].Date)
		}
	}
}

func TestDailyPV_Errors_FillAndClampDays(t *testing.T) {
	ft := &fakeTrends{pv: []repository.DayCount{{Date: time.Now().Format("2006-01-02"), Count: 9}}}
	svc := NewTelemetryService(ft, nil, nil, nil, nil)

	pv, err := svc.DailyPV(context.Background(), 0) // <=0 → 默认 7
	if err != nil {
		t.Fatal(err)
	}
	if len(pv) != 7 || pv[6].Count != 9 {
		t.Fatalf("pv want 7 points, today=9; got %d, %+v", len(pv), pv)
	}
	if ft.gotPv == 0 {
		t.Fatal("sinceUnix not passed to repo")
	}

	errs, err := svc.DailyErrors(context.Background(), 99) // >30 → 钳到 30
	if err != nil {
		t.Fatal(err)
	}
	if len(errs) != 30 {
		t.Fatalf("errors want 30 points when clamped, got %d", len(errs))
	}
	if ft.gotErr == 0 {
		t.Fatal("sinceUnix not passed to repo (errors)")
	}
}
