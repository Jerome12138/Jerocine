package mysql

import (
	"context"
	"regexp"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
	"gorm.io/driver/mysql"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// newMockDBRecorder 建一个记录所有实际 SQL(sqlmock 的 expected 正则仍照常校验)的 gorm 句柄。
func newMockDBRecorder(t *testing.T) (*gorm.DB, sqlmock.Sqlmock, *[]string) {
	t.Helper()
	var all []string
	inner := sqlmock.QueryMatcherRegexp
	sqlDB, mock, err := sqlmock.New(sqlmock.QueryMatcherOption(
		sqlmock.QueryMatcherFunc(func(expected, actual string) error {
			all = append(all, actual)
			return inner.Match(expected, actual)
		}),
	))
	if err != nil {
		t.Fatalf("sqlmock: %v", err)
	}
	t.Cleanup(func() { sqlDB.Close() })
	gdb, err := gorm.Open(mysql.New(mysql.Config{Conn: sqlDB, SkipInitializeWithVersion: true}),
		&gorm.Config{Logger: logger.Default.LogMode(logger.Silent)})
	if err != nil {
		t.Fatalf("gorm open: %v", err)
	}
	return gdb, mock, &all
}

// hasBareCol 判断 SQL 里出现列名 col（不是 col_xxx 这种更长标识符的前缀）。
func hasBareCol(sql, alias, col string) bool {
	re := regexp.MustCompile(`\b` + regexp.QuoteMeta(alias) + `\.` + regexp.QuoteMeta(col) + `\b`)
	return re.MatchString(sql)
}

// TestSyncShadowDbMeta_NoDbIdColumn movie_search 没有 db_id 列 —— 同步 SQL 只能写
// db_score / db_id_src（2026-12-29 线上 1054「Unknown column 'db_id'」的回归锁）。
func TestSyncShadowDbMeta_NoDbIdColumn(t *testing.T) {
	gdb, mock, all := newMockDBRecorder(t)
	mock.ExpectExec("UPDATE movie_search s JOIN movie m").WillReturnResult(sqlmock.NewResult(0, 3))

	if err := syncShadowDbMeta(gdb, []int64{1, 2}); err != nil {
		t.Fatalf("syncShadowDbMeta: %v", err)
	}
	if len(*all) == 0 {
		t.Fatal("没有捕获到 SQL")
	}
	sql := (*all)[0]
	if hasBareCol(sql, "s", "db_id") || hasBareCol(sql, "m", "db_id") {
		t.Fatalf("同步 SQL 不许引用 db_id 列(影子表没有): %s", sql)
	}
	for _, want := range []string{"s.db_score = m.db_score", "s.db_id_src = m.db_id_src"} {
		if !strings.Contains(sql, want) {
			t.Fatalf("同步 SQL 缺少 %q: %s", want, sql)
		}
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("unmet: %v", err)
	}
}

// TestSetDouban_ShadowUpdateHasNoDbId SetDouban 的 movie_search 那只 update 不许写 db_id
// （2026-12-29 线上 POST /manage/films/:mid/douban 1054 的回归锁）；movie 那只照旧写 db_id。
func TestSetDouban_ShadowUpdateHasNoDbId(t *testing.T) {
	gdb, mock, all := newMockDBRecorder(t)
	repo := NewMovieRepository(gdb)

	mock.ExpectBegin()
	mock.ExpectExec("UPDATE `movie`").WillReturnResult(sqlmock.NewResult(0, 1))
	mock.ExpectExec("UPDATE `movie_search`").WillReturnResult(sqlmock.NewResult(0, 1))
	mock.ExpectCommit()

	if err := repo.SetDouban(context.Background(), 127036, 36514978, 7.8); err != nil {
		t.Fatalf("SetDouban: %v", err)
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("unmet: %v", err)
	}

	var movieSQL, searchSQL string
	for _, s := range *all {
		if strings.HasPrefix(s, "UPDATE `movie` ") {
			movieSQL = s
		}
		if strings.HasPrefix(s, "UPDATE `movie_search` ") {
			searchSQL = s
		}
	}
	if movieSQL == "" || searchSQL == "" {
		t.Fatalf("没抓全两条 UPDATE: %v", *all)
	}
	// 真相源 movie：db_id / db_id_src / db_score 都要写
	for _, want := range []string{"`db_id`", "`db_id_src`", "`db_score`"} {
		if !strings.Contains(movieSQL, want) {
			t.Fatalf("movie update 缺少 %s: %s", want, movieSQL)
		}
	}
	// 影子表 movie_search：绝不出现 `db_id` 列，只写 db_id_src + db_score
	if strings.Contains(searchSQL, "`db_id`") {
		t.Fatalf("movie_search update 不许写 db_id: %s", searchSQL)
	}
	for _, want := range []string{"`db_id_src`", "`db_score`"} {
		if !strings.Contains(searchSQL, want) {
			t.Fatalf("movie_search update 缺少 %s: %s", want, searchSQL)
		}
	}
}
