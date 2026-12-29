package service

import (
	"context"
	"testing"
	"time"

	"server/internal/domain/repository"
	"server/internal/macrep"
)

// 源站字段 → 我们库的落点，必须与真实库结构一致（movie.cover / episodes_json / 下载不存）。
func TestFieldTarget(t *testing.T) {
	pic := fieldTarget(macrep.FieldPic)
	if pic.Column != "movie.cover" || !pic.Executable {
		t.Fatalf("封面落点错误: %+v", pic)
	}
	// 2026-11-25：播放地址已支持自动替换（episodes_json），因此可执行
	play := fieldTarget(macrep.FieldPlay)
	if play.Column != "movie_play_source.episodes_json" || !play.Executable {
		t.Fatalf("播放落点错误: %+v", play)
	}
	down := fieldTarget(macrep.FieldDown)
	if down.Column != "" || down.Executable {
		t.Fatalf("下载不应有落点/不可执行: %+v", down)
	}
	if unknown := fieldTarget("vod_area"); unknown.Column != "" || unknown.Executable || unknown.Note == "" {
		t.Fatalf("未知字段应无落点但要有说明: %+v", unknown)
	}
}

// 超长文案按**字符**截断，不能截出半个汉字。
func TestClipRunes(t *testing.T) {
	if got := clipRunes("域名替换", 2); got != "域名" {
		t.Fatalf("clipRunes = %q", got)
	}
	if got := clipRunes("abc", 10); got != "abc" {
		t.Fatalf("未超长不应改动: %q", got)
	}
}

// 公告日期只接受 2000-01-01 ~ 现在+1 天。
func TestValidAnnouncedAt(t *testing.T) {
	now := time.Now().UnixMilli()
	if !validAnnouncedAt(now) {
		t.Fatal("当前时间应合法")
	}
	if validAnnouncedAt(0) {
		t.Fatal("0 应判为非法")
	}
	old := time.Date(1999, 12, 31, 0, 0, 0, 0, time.Local).UnixMilli()
	if validAnnouncedAt(old) {
		t.Fatal("2000 年之前应判非法")
	}
	future := time.Now().Add(72 * time.Hour).UnixMilli()
	if validAnnouncedAt(future) {
		t.Fatal("超过 1 天的未来时间应判非法")
	}
}

// 来源 key / 完整 URL / 空值 三种入参都要能解析出可拉取地址。
func TestResolveDomainSource(t *testing.T) {
	if _, url := ResolveDomainSource(""); url == "" {
		t.Fatal("空入参应取默认来源")
	}
	src, url := ResolveDomainSource("lz")
	if src.Key != "lz" || url != DomainReplaceDefaultSource {
		t.Fatalf("按 key 解析错误: %+v %q", src, url)
	}
	custom, curl := ResolveDomainSource("https://example.com/a.html")
	if custom.Type != "custom" || curl != "https://example.com/a.html" {
		t.Fatalf("自定义地址解析错误: %+v %q", custom, curl)
	}
}

// 写操作后统计缓存必须失效（否则列表数字会停在旧值）。
func TestDomainStatsCacheInvalidate(t *testing.T) {
	domainStatsCache.mu.Lock()
	domainStatsCache.at = time.Now()
	domainStatsCache.counts = map[string]int64{"pending": 1}
	domainStatsCache.mu.Unlock()

	invalidateDomainStats()

	domainStatsCache.mu.Lock()
	defer domainStatsCache.mu.Unlock()
	if !domainStatsCache.at.IsZero() || domainStatsCache.counts != nil {
		t.Fatal("缓存未被清空")
	}
}

// 本库不存的字段（下载地址）入库就必须是 skipped，不能占"待处理"。
func TestDomainRuleFromParsed_DownFieldSkipped(t *testing.T) {
	r := macrep.Rule{Field: macrep.FieldDown, Type: "视频下载地址", FieldLabel: "视频下载",
		FromHost: "a.com", ToHost: "b.com", AnnouncedAt: 1700000000000}
	dr := domainRuleFromParsed(r, "https://www.lzizy.com/index.php/macrep.html", 1)
	if dr.State != "skipped" || dr.Note == "" {
		t.Fatalf("下载字段应标 skipped 并带原因, got state=%q note=%q", dr.State, dr.Note)
	}
	if dr.SourceKey != "lz" {
		t.Fatalf("来源标识错误: %q", dr.SourceKey)
	}
	// 封面保持 pending 且可执行
	pic := domainRuleFromParsed(macrep.Rule{Field: macrep.FieldPic, FromHost: "a.com", ToHost: "b.com"}, "https://www.lzizy.com/x", 1)
	if pic.State != "pending" {
		t.Fatalf("封面应为 pending, got %q", pic.State)
	}
}

// ---- 受影响检查（2026-12-29）：库里没有旧域名 ⇒ 自动标「无需替换」，有受影响才留「待处理」 ----

type fakeDomainSearch struct {
	repository.SearchRepository
	rule     repository.DomainRule // GetDomainRule 返回的规则（State 等）
	state    string
	note     string
	hits     int64
	queried  bool
	stateSet int
	// 记录 PlaySiteIDs 收到的 (master, code) —— 锁「按规则行自己的 scope/source_code 数命中」
	lastMaster bool
	lastCode   string
}

func (f *fakeDomainSearch) GetDomainRule(_ context.Context, id int64) (*repository.DomainRule, error) {
	r := f.rule
	r.ID = id
	r.State = f.state
	return &r, nil
}
func (f *fakeDomainSearch) SetDomainRuleState(_ context.Context, _ int64, state, note string) error {
	f.state = state
	f.note = note
	f.stateSet++
	return nil
}
func (f *fakeDomainSearch) CountCoverHost(_ context.Context, _ string) (int64, error) {
	f.queried = true
	return f.hits, nil
}
func (f *fakeDomainSearch) PlaySiteIDs(_ context.Context, master bool, code string) ([]string, error) {
	f.queried = true
	f.lastMaster, f.lastCode = master, code
	if master {
		return []string{"src_lz"}, nil
	}
	return []string{"src_sn"}, nil
}
func (f *fakeDomainSearch) CountPlayHost(_ context.Context, _ []string, _ string) (int64, error) {
	f.queried = true
	return f.hits, nil
}

func TestAutoSkipRuleIfNoHit(t *testing.T) {
	ctx := context.Background()
	picRule := repository.DomainRule{Field: macrep.FieldPic, Scope: "master", FromHost: "old.example.com"}
	playRule := repository.DomainRule{Field: macrep.FieldPlay, Scope: "master", FromHost: "v.old.com"}

	// 1) 待处理 + 库里没有该旧域名 ⇒ 标 skipped 并写备注
	fs := &fakeDomainSearch{rule: picRule, state: "pending", hits: 0}
	svc := &FilmService{search: fs}
	skipped, err := svc.autoSkipRuleIfNoHit(ctx, 7)
	if err != nil || !skipped {
		t.Fatalf("0 命中应自动跳过: skipped=%v err=%v", skipped, err)
	}
	if fs.state != "skipped" || fs.note != domainAutoSkipNote {
		t.Fatalf("状态/备注不对: state=%q note=%q", fs.state, fs.note)
	}

	// 2) 待处理 + 有受影响 ⇒ 保持 pending，不写状态
	fs = &fakeDomainSearch{rule: picRule, state: "pending", hits: 12}
	svc = &FilmService{search: fs}
	skipped, err = svc.autoSkipRuleIfNoHit(ctx, 7)
	if err != nil || skipped || fs.stateSet != 0 {
		t.Fatalf("有受影响不应跳过: skipped=%v stateSet=%d err=%v", skipped, fs.stateSet, err)
	}

	// 3) 已执行 / 已拒绝 / 已被取代 / 已跳过 ⇒ 尊重既有结论，连查都不查
	for _, st := range []string{"applied", "rejected", "merged", "skipped"} {
		fs = &fakeDomainSearch{rule: picRule, state: st, hits: 0}
		svc = &FilmService{search: fs}
		skipped, _ = svc.autoSkipRuleIfNoHit(ctx, 7)
		if skipped || fs.queried || fs.stateSet != 0 {
			t.Fatalf("状态 %s 不应被复查/改写", st)
		}
	}

	// 4) 播放规则同样按命中数判定
	fs = &fakeDomainSearch{rule: playRule, state: "pending", hits: 3}
	svc = &FilmService{search: fs}
	if skipped, _ = svc.autoSkipRuleIfNoHit(ctx, 8); skipped {
		t.Fatal("播放规则有命中不应跳过")
	}
	fs = &fakeDomainSearch{rule: playRule, state: "pending", hits: 0}
	svc = &FilmService{search: fs}
	if skipped, _ = svc.autoSkipRuleIfNoHit(ctx, 8); !skipped {
		t.Fatal("播放规则 0 命中应自动跳过")
	}

	// 5) 命中口径必须取**规则行自己**的 scope/source_code（2026-12-29 审查）：
	//    拉取时 created=false 命中的可能是人工录入的从站规则 —— 按公告的 master/"" 去数会把
	//    一条其实有命中的从站规则错标成「无需替换」。
	slaveRule := repository.DomainRule{
		Field: macrep.FieldPlay, Scope: "slave", SourceCode: "src_sn", FromHost: "v.old.com",
	}
	fs = &fakeDomainSearch{rule: slaveRule, state: "pending", hits: 0}
	svc = &FilmService{search: fs}
	if _, _ = svc.autoSkipRuleIfNoHit(ctx, 9); fs.lastMaster || fs.lastCode != "src_sn" {
		t.Fatalf("应按规则自己的从站口径数命中: master=%v code=%q", fs.lastMaster, fs.lastCode)
	}
	// scope 为空的历史行按主站（与 toDomainRuleView 同口径）
	fs = &fakeDomainSearch{rule: repository.DomainRule{Field: macrep.FieldPlay, FromHost: "v.old.com"},
		state: "pending", hits: 1}
	svc = &FilmService{search: fs}
	if _, _ = svc.autoSkipRuleIfNoHit(ctx, 10); !fs.lastMaster {
		t.Fatal("scope 为空应按主站口径")
	}

	// 6) 下载字段本库不存 ⇒ 命中恒 0（不会被当成"有受影响"）
	fs = &fakeDomainSearch{rule: repository.DomainRule{Field: macrep.FieldDown, FromHost: "x.com"}, state: "pending", hits: 99}
	svc = &FilmService{search: fs}
	if skipped, _ = svc.autoSkipRuleIfNoHit(ctx, 11); !skipped {
		t.Fatal("下载字段命中恒 0 ⇒ 应自动跳过")
	}
	if n, _ := svc.domainRuleHitCount(ctx, macrep.FieldDown, "master", "", "x.com"); n != 0 {
		t.Fatalf("下载字段命中应恒 0, got %d", n)
	}
}
