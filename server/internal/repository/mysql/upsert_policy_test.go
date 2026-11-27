package mysql

import (
	"strings"
	"testing"

	"gorm.io/gorm/clause"
)

// 采集 upsert 的口径（2026-11-27 用户要求）：
//
//	db_id / db_score 以本地已查到的值为准，源站值只兜底；
//	源站给 0/空不覆盖已有值；本地 db_id 本身来自源站时允许源站自我修正。
func TestUpsertPolicyProtectsLocalDbMeta(t *testing.T) {
	exprs := map[string]string{}
	for _, a := range upsertAssignments([]string{"db_id", "db_score", "hot_score", "pub_date", "name", "year"}, true) {
		e, ok := a.Value.(clause.Expr)
		if !ok {
			t.Fatalf("%s 应为 clause.Expr", a.Column.Name)
		}
		exprs[a.Column.Name] = e.SQL
	}

	if !strings.Contains(exprs["db_id"], "db_id = 0 OR db_id_src = 0") {
		t.Fatalf("db_id 应只在本地为空或来源为源站时采纳源站值，实际: %s", exprs["db_id"])
	}
	if !strings.Contains(exprs["db_id"], "VALUES(db_id) > 0") {
		t.Fatalf("源站给 0 时不得覆盖，实际: %s", exprs["db_id"])
	}
	if !strings.Contains(exprs["db_score"], "db_score = 0") {
		t.Fatalf("db_score 应只在本地为 0 时采纳源站值，实际: %s", exprs["db_score"])
	}
	if !strings.Contains(exprs["hot_score"], "VALUES(db_score) = db_score") {
		t.Fatalf("保留本地评分时热度分也不应被源站口径重算，实际: %s", exprs["hot_score"])
	}
	if exprs["name"] != "VALUES(name)" {
		t.Fatalf("我们从不改写的列不保护，仍跟随源站，实际: %s", exprs["name"])
	}
	if !strings.Contains(exprs["year"], "info_locked = 1") {
		t.Fatalf("year 是我们会改写的列，锁定行应保留本地值，实际: %s", exprs["year"])
	}

	// 影子表没有 info_locked 列，必须关掉锁定表达式，否则 SQL 直接报错
	plain := map[string]string{}
	for _, a := range upsertAssignments([]string{"name", "year"}, false) {
		plain[a.Column.Name] = a.Value.(clause.Expr).SQL
	}
	if plain["name"] != "VALUES(name)" {
		t.Fatalf("movie_search 侧仍应覆盖写，实际: %s", plain["name"])
	}
}
