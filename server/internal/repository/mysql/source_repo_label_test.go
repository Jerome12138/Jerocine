package mysql

import (
	"context"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"

	"server/internal/domain/entity"
)

// TestSourceRepoUpsert_UpdatesLabel 锁住采集源 upsert 的更新列: 标签/副标签必须在
// ON DUPLICATE KEY UPDATE 里（否则后台编辑保存后标签不生效）; 而 grade_score / created_at
// 属于服务端管辖字段, 不得进更新列（编辑/启停会把人工优先级静默清零）。
func TestSourceRepoUpsert_UpdatesLabel(t *testing.T) {
	gdb, mock, lastSQL := newMockDBCapture(t)
	repo := NewCollectSourceRepository(gdb)
	mock.ExpectBegin()
	mock.ExpectExec(".*").WillReturnResult(sqlmock.NewResult(0, 1))
	mock.ExpectCommit()

	src := &entity.CollectSource{Id: "src_yz", Name: "优质", Uri: "https://api.yzzy-api.com/inc/apijson.php",
		Label: "蓝光3", SubLabel: "高清"}
	if err := repo.Upsert(context.Background(), src); err != nil {
		t.Fatalf("upsert: %v", err)
	}
	sql := *lastSQL
	idx := strings.Index(sql, "ON DUPLICATE KEY UPDATE")
	if idx < 0 {
		t.Fatalf("期望走 ON DUPLICATE KEY UPDATE: %s", sql)
	}
	update := sql[idx:]
	for _, col := range []string{"label", "sub_label"} {
		if !strings.Contains(update, col) {
			t.Fatalf("更新子句缺 %s: %s", col, update)
		}
	}
	for _, banned := range []string{"grade_score", "created_at"} {
		if strings.Contains(update, banned) {
			t.Fatalf("更新子句不应含 %s: %s", banned, update)
		}
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("unmet expectations: %v", err)
	}
}
