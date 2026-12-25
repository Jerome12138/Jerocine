package mysql

import (
	"context"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
	"gorm.io/driver/mysql"
	"gorm.io/gorm"
)

func TestSourceSpeedSampleRepo_P90Since(t *testing.T) {
	sqlDB, mock, err := sqlmock.New(sqlmock.QueryMatcherOption(sqlmock.QueryMatcherEqual))
	if err != nil {
		t.Fatalf("sqlmock: %v", err)
	}
	gdb, err := gorm.Open(mysql.New(mysql.Config{Conn: sqlDB, SkipInitializeWithVersion: true}), &gorm.Config{})
	if err != nil {
		t.Fatalf("gorm: %v", err)
	}
	repo := &sourceSpeedSampleRepo{db: gdb}

	mock.ExpectQuery(sourceSpeedP90SQL).
		WithArgs(int64(1700000000000)).
		WillReturnRows(sqlmock.NewRows([]string{"source_id", "p90_ms", "samples"}).
			AddRow("src_lz", int64(980), 12).
			AddRow("src_bf", int64(2400), 3))

	out, err := repo.P90Since(context.Background(), 1700000000000)
	if err != nil {
		t.Fatalf("P90Since: %v", err)
	}
	if len(out) != 2 {
		t.Fatalf("rows=%d, want 2", len(out))
	}
	if out[0].SourceId != "src_lz" || out[0].P90Ms != 980 || out[0].Samples != 12 {
		t.Fatalf("row0 = %+v", out[0])
	}
	if out[1].SourceId != "src_bf" || out[1].P90Ms != 2400 || out[1].Samples != 3 {
		t.Fatalf("row1 = %+v", out[1])
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("expectations: %v", err)
	}
}
