package mysql

import (
	"context"
	"regexp"
	"strings"
	"testing"

	"github.com/DATA-DOG/go-sqlmock"
)

// 2026-12-18 线上：封面图床换域名（p.lzp261118.com → p.lzp261211.com）时，
// ApplyCoverReplace 只换了 movie.cover / movie_search.cover；banner.poster 是
// 采纳自动位时存下的**绝对地址快照**，没跟着换 → hero 侧栏竖图永远指向旧域名
// （该域名在国内 DNS 已被污染，图片打不开；服务端海外仍 200，只有用户侧看得见）。
//
// 本用例把「banner.poster / banner.image 也随封面域名替换」钉住。
func TestApplyCoverReplace_AlsoRewritesBannerPosterAndImage(t *testing.T) {
	gdb, mock, lastSQL := newMockDBCapture(t)
	repo := NewSearchRepository(gdb)

	// 两轮游标查询都没有命中（movie 里已无旧域名）→ 直接退 0，跳过分批循环
	sel := regexp.QuoteMeta("SELECT COALESCE(MAX(mid),0) FROM (SELECT mid FROM movie")
	mock.ExpectQuery(sel).WillReturnRows(sqlmock.NewRows([]string{"x"}).AddRow(0))
	mock.ExpectQuery(sel).WillReturnRows(sqlmock.NewRows([]string{"x"}).AddRow(0))
	// 轮播位贴图：带协议（REPLACE）/ 裸域名前缀（CONCAT）两种形态 × poster/image 两列
	for _, col := range []string{"poster", "image"} {
		mock.ExpectExec(regexp.QuoteMeta("UPDATE banner SET "+col+" = REPLACE(" + col)).
			WillReturnResult(sqlmock.NewResult(0, 1))
		mock.ExpectExec(regexp.QuoteMeta("UPDATE banner SET "+col+" = CONCAT(?, SUBSTRING(" + col)).
			WillReturnResult(sqlmock.NewResult(0, 0))
	}

	if _, err := repo.ApplyCoverReplace(
		context.Background(), 309, "p.lzp261118.com", "p.lzp261211.com", 0, 0, nil); err != nil {
		t.Fatalf("ApplyCoverReplace: %v", err)
	}
	if err := mock.ExpectationsWereMet(); err != nil {
		t.Fatalf("banner 上的四条 UPDATE 应全部执行: %v", err)
	}
	if !strings.Contains(*lastSQL, "banner") {
		t.Fatalf("最后一条语句应是 banner 更新，实际: %s", *lastSQL)
	}
}