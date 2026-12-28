package mysql

import (
	"context"
	"reflect"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"

	"server/internal/domain/repository"
)

// TestHotBoardPage_PidFilterUsesPidOrCid 热榜页分类筛选必须与 /films、分类页同口径:
// (m.pid = ? OR m.cid = ?) —— 采集源直挂影片 pid=0 只有 cid=X(短剧/AI漫剧等整类),
// 只按 m.pid 查会整类漏光, 表现为「热榜页筛选后显示无数据」。
func TestHotBoardPage_PidFilterUsesPidOrCid(t *testing.T) {
	gdb, mock, last := newMockDBCapture(t)
	repo := NewSearchRepository(gdb)

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT count(.+) FROM movie_search m").
		WillReturnRows(sqlmock.NewRows([]string{"count"}).AddRow(0))
	mock.ExpectQuery("SELECT (.+) FROM movie_search m").
		WillReturnRows(sqlmock.NewRows([]string{"mid"}))

	if _, _, err := repo.HotBoardPage(context.Background(), "", repository.FilterSpec{Pid: 46}, "hot", repository.Page{}); err != nil {
		t.Fatalf("HotBoardPage: %v", err)
	}
	if !strings.Contains(*last, "(m.pid = ? OR m.cid = ?)") {
		t.Fatalf("热榜分类筛选缺少 (m.pid=? OR m.cid=?) 口径: %s", *last)
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("sqlmock expectations: %v", err)
	}
}

// TestHotBoardFilterFacets_PidsUnion 分类维度聚合: 取在榜影片的 pid 与 cid 并集(去重升序),
// 前端据此只列「有数据」的分类 —— 空分类(演员)/不在豆瓣榜的分类(AI漫剧)被剔除。
func TestHotBoardFilterFacets_PidsUnion(t *testing.T) {
	gdb, mock, _ := newMockDBCapture(t)
	repo := NewSearchRepository(gdb)

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `year`").
		WillReturnRows(sqlmock.NewRows([]string{"year"}).AddRow(2026))

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT area AS v, COUNT").
		WillReturnRows(sqlmock.NewRows([]string{"v", "c"}).AddRow("中国大陆", 3))

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT language AS v, COUNT").
		WillReturnRows(sqlmock.NewRows([]string{"v", "c"}).AddRow("国语", 3))

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `pid`").
		WillReturnRows(sqlmock.NewRows([]string{"pid"}).AddRow(2).AddRow(1))

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `cid`").
		WillReturnRows(sqlmock.NewRows([]string{"cid"}).AddRow(2).AddRow(46))

	got, err := repo.HotBoardFilterFacets(context.Background())
	if err != nil {
		t.Fatalf("HotBoardFilterFacets: %v", err)
	}
	want := []int64{1, 2, 46}
	if !reflect.DeepEqual(got.Pids, want) {
		t.Fatalf("Pids = %v, want %v (pid/cid 并集去重升序)", got.Pids, want)
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("sqlmock expectations: %v", err)
	}
}

// TestHotBoardFilterFacets_EmptyPidsNotNil 无在榜影片时 Pids 为空切片(JSON `[]` 而非 null),
// 前端判 `filters.pids ? new Set(...) : null` 时不会把 null 误当「后端没给」。
func TestHotBoardFilterFacets_EmptyPidsNotNil(t *testing.T) {
	gdb, mock, _ := newMockDBCapture(t)
	repo := NewSearchRepository(gdb)

	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `year`").
		WillReturnRows(sqlmock.NewRows([]string{"year"}))
	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT area AS v, COUNT").
		WillReturnRows(sqlmock.NewRows([]string{"v", "c"}))
	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT language AS v, COUNT").
		WillReturnRows(sqlmock.NewRows([]string{"v", "c"}))
	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `pid`").
		WillReturnRows(sqlmock.NewRows([]string{"pid"}))
	expectHiddenCats(mock)
	mock.ExpectQuery("SELECT DISTINCT `cid`").
		WillReturnRows(sqlmock.NewRows([]string{"cid"}))

	got, err := repo.HotBoardFilterFacets(context.Background())
	if err != nil {
		t.Fatalf("HotBoardFilterFacets: %v", err)
	}
	if got.Pids == nil {
		t.Fatalf("Pids 不应为 nil(JSON 应为 [] 而非 null)")
	}
	if len(got.Pids) != 0 {
		t.Fatalf("Pids = %v, want empty", got.Pids)
	}
}
