package service

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
	"server/internal/platform/blobstore"
)

// fakeVersionRepo 内存版 AppVersionRepository（只实现本文件用例用到的语义）。
type fakeVersionRepo struct {
	latest    *entity.AppVersion
	latestErr error
	created   []*entity.AppVersion
	list      []entity.AppVersion
	actives   []entity.AppVersion
	byID      map[int64]*entity.AppVersion

	activated   []int64 // SetActive(true) 的 id 记录
	deactivated []int64 // SetActive(false) 的 id 记录
	changelog   map[int64]string
}

func (f *fakeVersionRepo) Latest(_ context.Context, _ int8) (*entity.AppVersion, error) {
	if f.latestErr != nil {
		return nil, f.latestErr
	}
	return f.latest, nil
}

func (f *fakeVersionRepo) List(_ context.Context, _ repository.Page) ([]entity.AppVersion, int64, error) {
	return f.list, int64(len(f.list)), nil
}

func (f *fakeVersionRepo) Create(_ context.Context, v *entity.AppVersion) error {
	f.created = append(f.created, v)
	return nil
}

func (f *fakeVersionRepo) Get(_ context.Context, id int64) (*entity.AppVersion, error) {
	if v, ok := f.byID[id]; ok {
		return v, nil
	}
	return nil, domain.ErrNotFound
}

func (f *fakeVersionRepo) ListActive(_ context.Context, channel int8) ([]entity.AppVersion, error) {
	var out []entity.AppVersion
	for _, v := range f.actives {
		if v.Channel == channel {
			out = append(out, v)
		}
	}
	return out, nil
}

func (f *fakeVersionRepo) SetActive(_ context.Context, id int64, active bool) error {
	if active {
		f.activated = append(f.activated, id)
	} else {
		f.deactivated = append(f.deactivated, id)
	}
	return nil
}

func (f *fakeVersionRepo) UpdateChangelog(_ context.Context, id int64, cl string) error {
	if f.changelog == nil {
		f.changelog = map[int64]string{}
	}
	f.changelog[id] = cl
	return nil
}

// TestCreateVersionRejectsBadRecords 发版记录必须"能真的被客户端识别"（2026-12-15）。
//
// 客户端只按 versionCode 单调递增比较、只认非空 apkUrl：一条坏记录不会报错，
// 只会静默地"永远不提示更新"。所以在写入前拦掉，别指望客户端兜底。
func TestCreateVersionRejectsBadRecords(t *testing.T) {
	ctx := context.Background()

	cases := []struct {
		name string
		repo *fakeVersionRepo
		v    *entity.AppVersion
	}{
		{"versionCode 为 0", &fakeVersionRepo{}, &entity.AppVersion{VersionName: "1.2.0", ApkUrl: "https://x/a.apk"}},
		{"versionName 为空", &fakeVersionRepo{}, &entity.AppVersion{VersionCode: 1208, ApkUrl: "https://x/a.apk"}},
		{"apkUrl 为空", &fakeVersionRepo{}, &entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0"}},
		{"apkUrl 全是空白", &fakeVersionRepo{}, &entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "   "}},
		{"渠道非法", &fakeVersionRepo{}, &entity.AppVersion{Channel: 5, VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "https://x/a.apk"}},
		{"撞号（不大于现有最大）", &fakeVersionRepo{latest: &entity.AppVersion{VersionCode: 1208}},
			&entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "https://x/a.apk"}},
		{"回退（小于现有最大）", &fakeVersionRepo{latest: &entity.AppVersion{VersionCode: 1300}},
			&entity.AppVersion{VersionCode: 1299, VersionName: "1.2.0", ApkUrl: "https://x/a.apk"}},
	}
	for _, c := range cases {
		s := &ManageService{versions: c.repo}
		err := s.CreateVersion(ctx, c.v)
		if !errors.Is(err, domain.ErrInvalidArgument) {
			t.Fatalf("%s：应被拒绝（ErrInvalidArgument），实际 %v", c.name, err)
		}
		if len(c.repo.created) != 0 {
			t.Fatalf("%s：被拒绝时不能落库", c.name)
		}
	}
}

// TestCreateVersionAcceptsFirstAndIncreasing 正常路径：首次发版（库里还没有）与递增都放行，
// 且落库前把 versionName/apkUrl 的空白裁掉（否则客户端标题与地址会带空格）。
func TestCreateVersionAcceptsFirstAndIncreasing(t *testing.T) {
	ctx := context.Background()

	first := &fakeVersionRepo{latest: nil, latestErr: domain.ErrNotFound}
	s := &ManageService{versions: first}
	v := &entity.AppVersion{VersionCode: 1208, VersionName: " 1.2.0 ", ApkUrl: " https://x/a.apk "}
	if err := s.CreateVersion(ctx, v); err != nil {
		t.Fatalf("首次发版应通过：%v", err)
	}
	if v.VersionName != "1.2.0" || v.ApkUrl != "https://x/a.apk" {
		t.Fatalf("应裁掉首尾空白，实际 name=%q url=%q", v.VersionName, v.ApkUrl)
	}

	up := &fakeVersionRepo{latest: &entity.AppVersion{VersionCode: 1208}}
	s2 := &ManageService{versions: up}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		VersionCode: 1209, VersionName: "1.2.1", ApkUrl: "https://x/a.apk",
	}); err != nil {
		t.Fatalf("递增应通过：%v", err)
	}
	if len(up.created) != 1 {
		t.Fatal("应落库一次")
	}
}

// TestUploadApkRejectsNonApk 上送闸门（2026-12-15 审查发现）：
//
// 落盘目录由 nginx 以 /filestore/ 静态直服 —— 任意文件都能传的话，一个 .html 就能在同域
// 被当网页渲染（存储型 XSS，可读 cookie 里的 token）。两道闸各测一次：
// 后缀不对、后缀对但内容不是 zip。
func TestUploadApkRejectsNonApk(t *testing.T) {
	s := &ManageService{}
	zipHead := []byte{0x50, 0x4b, 0x03, 0x04, 0x14, 0x00}

	if _, err := s.UploadApk(context.Background(), "evil.html", zipHead); err == nil {
		t.Fatal("非 .apk 后缀必须被拒")
	}
	if _, err := s.UploadApk(context.Background(), "a.apk", []byte("<html>hi")); err == nil {
		t.Fatal("后缀对但内容不是 zip 必须被拒")
	}
}

// TestListVersionsAbsolutizesApkUrl 管理端列表的 apkUrl 必须是**能直接复制出去下载的完整地址**（2026-12-27）。
//
// 库里存的是裸 key / 根相对 `/filestore/apk/x.apk`：Android 客户端那侧有 absolutizeAPK（/app/version/latest），
// 但管理端 list 此前原样回值 —— 页面上拿不到完整链接。两者现在走同一个函数，不许各拼一套。
func TestListVersionsAbsolutizesApkUrl(t *testing.T) {
	ctx := context.Background()
	site := &fakeSiteCfgRepo{cfg: &entity.SiteConfig{Domain: "web.example.com/"}}
	repo := &fakeVersionRepo{list: []entity.AppVersion{
		{Id: 2, VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "/filestore/apk/Jerocine-1.2.0.apk"},
		{Id: 1, VersionCode: 1207, VersionName: "1.1.9", ApkUrl: "https://cdn.example.com/apk/old.apk"},
	}}
	s := &ManageService{versions: repo, siteCfg: site}

	got, total, err := s.ListVersions(ctx, repository.Page{Current: 1, Size: 20})
	if err != nil {
		t.Fatalf("ListVersions: %v", err)
	}
	if total != 2 || len(got) != 2 {
		t.Fatalf("条数不对: total=%d len=%d", total, len(got))
	}
	if want := "https://web.example.com/filestore/apk/Jerocine-1.2.0.apk"; got[0].ApkUrl != want {
		t.Fatalf("根相对地址应补站点域名，want %q got %q", want, got[0].ApkUrl)
	}
	if got[1].ApkUrl != "https://cdn.example.com/apk/old.apk" {
		t.Fatalf("已是绝对地址不能改写，got %q", got[1].ApkUrl)
	}
	// 与客户端最新版本口径同源：同一个 absolutizeAPK
	if want := absolutizeAPK(ctx, site, &repo.list[0]); got[0].ApkUrl != want.ApkUrl {
		t.Fatalf("管理端与客户端绝对化结果不一致: %q vs %q", got[0].ApkUrl, want.ApkUrl)
	}
	// 不能就地改到 repo 里的实体（ManageService 只是出参拷贝）
	if repo.list[0].ApkUrl != "/filestore/apk/Jerocine-1.2.0.apk" {
		t.Fatalf("不应改写仓储层返回的原值，got %q", repo.list[0].ApkUrl)
	}
}

// countingSiteCfgRepo 记 site_config 的 Get 次数（验「批量绝对化只查一次域名」）。
type countingSiteCfgRepo struct {
	fakeSiteCfgRepo
	gets int
}

func (c *countingSiteCfgRepo) Get(ctx context.Context) (*entity.SiteConfig, error) {
	c.gets++
	return c.fakeSiteCfgRepo.Get(ctx)
}

// TestListVersionsFetchesSiteDomainOnce 批量绝对化不能变成 N+1（2026-12-27 评审 N-9）。
//
// 原先循环里逐行调 absolutizeAPK，其内部每行 siteCfg.Get 一次 → 20 条版本记录 20 次查询。
// 现在域名整批只取一次：多行根相对地址 → Get 只调 1 次，且每行仍补上域名。
func TestListVersionsFetchesSiteDomainOnce(t *testing.T) {
	ctx := context.Background()
	site := &countingSiteCfgRepo{fakeSiteCfgRepo: fakeSiteCfgRepo{cfg: &entity.SiteConfig{Domain: "web.example.com/"}}}
	repo := &fakeVersionRepo{list: []entity.AppVersion{
		{Id: 3, VersionCode: 1209, VersionName: "1.2.1", ApkUrl: "/filestore/apk/c.apk"},
		{Id: 2, VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "/filestore/apk/b.apk"},
		{Id: 1, VersionCode: 1207, VersionName: "1.1.9", ApkUrl: "/filestore/apk/a.apk"},
	}}
	s := &ManageService{versions: repo, siteCfg: site}

	got, _, err := s.ListVersions(ctx, repository.Page{Current: 1, Size: 20})
	if err != nil {
		t.Fatalf("ListVersions: %v", err)
	}
	if site.gets != 1 {
		t.Fatalf("站点域名整批应只查一次，实际 Get=%d 次", site.gets)
	}
	for i, want := range []string{
		"https://web.example.com/filestore/apk/c.apk",
		"https://web.example.com/filestore/apk/b.apk",
		"https://web.example.com/filestore/apk/a.apk",
	} {
		if got[i].ApkUrl != want {
			t.Fatalf("第 %d 行绝对化不对: want %q got %q", i, want, got[i].ApkUrl)
		}
	}
}

// TestListVersionsAllAbsoluteDoesNotQuerySite 全是绝对地址/空值时不查 site_config（不需要域名）。
func TestListVersionsAllAbsoluteDoesNotQuerySite(t *testing.T) {
	ctx := context.Background()
	site := &countingSiteCfgRepo{fakeSiteCfgRepo: fakeSiteCfgRepo{cfg: &entity.SiteConfig{Domain: "web.example.com"}}}
	repo := &fakeVersionRepo{list: []entity.AppVersion{
		{Id: 1, VersionCode: 1207, VersionName: "1.1.9", ApkUrl: "https://cdn.example.com/apk/a.apk"},
	}}
	s := &ManageService{versions: repo, siteCfg: site}
	if _, _, err := s.ListVersions(ctx, repository.Page{Current: 1}); err != nil {
		t.Fatalf("ListVersions: %v", err)
	}
	if site.gets != 0 {
		t.Fatalf("全是绝对地址时不该查站点配置，实际 Get=%d 次", site.gets)
	}
}

// TestUploadApkAcceptsParenFileName 发版包名带括号（Jerocine-TV-v1.2.0(1234).apk）。
//
// 2026-12-27 线上实测：管理端上传接口拿原文件名当 blob key，
// blobstore 的 object key 白名单只允许 [A-Za-z0-9._/-]，括号被拒 → 上传 500
// `blobstore: invalid object key`，页面上「上传失败」。
// 这里锁住「括号文件名能存，且返回 /filestore/apk/... 可下载地址」。
func TestUploadApkAcceptsParenFileName(t *testing.T) {
	dir := t.TempDir()
	s := &ManageService{blob: blobstore.NewLocal(dir, "/filestore/")}
	zipHead := []byte{0x50, 0x4b, 0x03, 0x04, 0x14, 0x00}

	got, err := s.UploadApk(context.Background(), "Jerocine-TV-v1.2.0(1234).apk", zipHead)
	if err != nil {
		t.Fatalf("带括号的发版包名应能上传，got err=%v", err)
	}
	if got != "/filestore/apk/Jerocine-TV-v1.2.0(1234).apk" {
		t.Fatalf("返回地址 = %q", got)
	}
	if _, err := os.Stat(filepath.Join(dir, "apk", "Jerocine-TV-v1.2.0(1234).apk")); err != nil {
		t.Fatalf("文件没落盘: %v", err)
	}
}

// TestCreateVersionDeactivatesSameGroupOldActive 发新版本 → 同 (渠道+灰度名单) 组旧的生效版本自动失效（2026-12-28）。
//
// 组 = channel + 灰度白名单（按集合比，顺序/空白无关）；别的渠道、别的名单组的生效版本不受影响。
// 新发布的版本默认 active=true（否则发完没人能收到更新）。
func TestCreateVersionDeactivatesSameGroupOldActive(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 10, Channel: 0, Whitelist: entity.StringSlice{}, Active: true},
		{Id: 11, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: true},
		{Id: 12, Channel: 1, Whitelist: entity.StringSlice{}, Active: true},
	}}
	s := &ManageService{versions: repo}

	v := &entity.AppVersion{Channel: 0, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk"}
	if err := s.CreateVersion(ctx, v); err != nil {
		t.Fatalf("CreateVersion: %v", err)
	}
	if !v.Active {
		t.Fatal("新发布的版本默认应生效")
	}
	if len(repo.deactivated) != 1 || repo.deactivated[0] != 10 {
		t.Fatalf("应只让同组（channel 0 + 空名单）的旧版本 10 失效，got %v", repo.deactivated)
	}

	// 带名单的新版本 → 只顶掉同名单组（11）的生效版本，不影响别的组
	repo2 := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 10, Channel: 0, Whitelist: entity.StringSlice{}, Active: true},
		{Id: 11, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: true},
	}}
	s2 := &ManageService{versions: repo2}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1301, VersionName: "1.3.1", ApkUrl: "https://x/a.apk",
		Whitelist: entity.StringSlice{" 10001 "}, // 空白/顺序不影响同组判定
	}); err != nil {
		t.Fatalf("CreateVersion(white): %v", err)
	}
	if len(repo2.deactivated) != 1 || repo2.deactivated[0] != 11 {
		t.Fatalf("应只让同名单组（10001）的 11 失效，got %v", repo2.deactivated)
	}
}

// TestSetVersionActiveSwitchesWithinGroup 手动 生效/失效（2026-12-28）：
// 设为生效 → 同组其它生效的自动失效（组内同一时间只 1 条生效）；设为失效 → 只置自己。
func TestSetVersionActiveSwitchesWithinGroup(t *testing.T) {
	ctx := context.Background()
	old := &entity.AppVersion{Id: 20, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: false}
	repo := &fakeVersionRepo{
		byID: map[int64]*entity.AppVersion{20: old},
		actives: []entity.AppVersion{
			{Id: 21, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: true}, // 同组当前生效
			{Id: 22, Channel: 0, Whitelist: entity.StringSlice{}, Active: true},        // 别的组
		},
	}
	s := &ManageService{versions: repo}
	if err := s.SetVersionActive(ctx, 20, true); err != nil {
		t.Fatalf("SetVersionActive(true): %v", err)
	}
	if len(repo.deactivated) != 1 || repo.deactivated[0] != 21 {
		t.Fatalf("激活旧版时应把同组当前生效的 21 失效（不影响 22），got %v", repo.deactivated)
	}
	if len(repo.activated) != 1 || repo.activated[0] != 20 {
		t.Fatalf("应把 20 置生效，got %v", repo.activated)
	}

	// 设为失效只动自己
	repo2 := &fakeVersionRepo{
		byID:    map[int64]*entity.AppVersion{21: {Id: 21, Channel: 0, Active: true}},
		actives: []entity.AppVersion{{Id: 21, Channel: 0, Active: true}},
	}
	s2 := &ManageService{versions: repo2}
	if err := s2.SetVersionActive(ctx, 21, false); err != nil {
		t.Fatalf("SetVersionActive(false): %v", err)
	}
	if len(repo2.deactivated) != 1 || repo2.deactivated[0] != 21 || len(repo2.activated) != 0 {
		t.Fatalf("失效只置自己: deact=%v act=%v", repo2.deactivated, repo2.activated)
	}
}

// TestSetVersionActiveMissingID 不存在的 id 返回 ErrNotFound（由 handler 转 404）。
func TestSetVersionActiveMissingID(t *testing.T) {
	s := &ManageService{versions: &fakeVersionRepo{}}
	if err := s.SetVersionActive(context.Background(), 999, true); !errors.Is(err, domain.ErrNotFound) {
		t.Fatalf("应返回 ErrNotFound，got %v", err)
	}
}

// TestUpdateVersionChangelog 允许编辑「更新说明」（2026-12-28）；不存在的 id 拒绝。
func TestUpdateVersionChangelog(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{byID: map[int64]*entity.AppVersion{5: {Id: 5, Changelog: "旧说明"}}}
	s := &ManageService{versions: repo}
	if err := s.UpdateVersionChangelog(ctx, 5, "  新说明  "); err != nil {
		t.Fatalf("UpdateVersionChangelog: %v", err)
	}
	if repo.changelog[5] != "新说明" {
		t.Fatalf("应裁掉空白写入新说明，got %q", repo.changelog[5])
	}
	if err := s.UpdateVersionChangelog(ctx, 404, "x"); !errors.Is(err, domain.ErrNotFound) {
		t.Fatalf("不存在的 id 应 ErrNotFound，got %v", err)
	}
}

// TestWhitelistGroupKey 灰度名单按集合比（顺序/空白/重复无关）；空名单与 nil 同组。
func TestWhitelistGroupKey(t *testing.T) {
	if whitelistGroupKey(entity.StringSlice{"10002", "10001"}) != whitelistGroupKey(entity.StringSlice{"10001", "10002", " 10001 "}) {
		t.Fatal("顺序/空白/重复不影响分组")
	}
	if whitelistGroupKey(nil) != whitelistGroupKey(entity.StringSlice{}) {
		t.Fatal("nil 与空名单同组")
	}
	if whitelistGroupKey(entity.StringSlice{"10001"}) == whitelistGroupKey(nil) {
		t.Fatal("非空名单与空名单不是同组")
	}
}

// TestLatestVersionPicksActiveVisible 公开面的版本下发（2026-12-28 active 语义）：
// 只看生效记录；筛掉对该用户不可见的（非空名单+不在名单里）；剩下的取 version_code 最高的。
// 没有可见的生效版本 → 兜底 v1.0（客户端比大小后不提示）。
func TestLatestVersionPicksActiveVisible(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 1, Channel: 0, VersionCode: 1234, VersionName: "1.2.0", ApkUrl: "https://x/a.apk", Active: true},
		{Id: 2, Channel: 0, VersionCode: 1235, VersionName: "1.3.0", ApkUrl: "https://x/b.apk", Active: true,
			Whitelist: entity.StringSlice{"10001"}},
		{Id: 3, Channel: 1, VersionCode: 999, VersionName: "0.9", ApkUrl: "https://x/c.apk", Active: true},
	}}
	s := &ConfigService{versions: repo, siteCfg: &fakeSiteCfgRepo{cfg: &entity.SiteConfig{Domain: "https://x"}}}

	got := s.LatestVersion(ctx, 0, 10001)
	if got.Id != 2 {
		t.Fatalf("名单内用户应拿到名单版本（1235），got id=%d v=%d", got.Id, got.VersionCode)
	}
	got = s.LatestVersion(ctx, 0, 99999)
	if got.Id != 1 {
		t.Fatalf("名单外用户应拿到全量生效版本（1234），got id=%d v=%d", got.Id, got.VersionCode)
	}
	got = s.LatestVersion(ctx, 0, 0)
	if got.Id != 1 {
		t.Fatalf("匿名应拿到全量生效版本，got id=%d", got.Id)
	}
	got = s.LatestVersion(ctx, 1, 0)
	if got.Id != 3 {
		t.Fatalf("channel 1 应拿到自己的生效版本，got id=%d", got.Id)
	}

	// 没有生效版本 → 兜底 v1.0
	repoEmpty := &fakeVersionRepo{}
	s2 := &ConfigService{versions: repoEmpty, siteCfg: &fakeSiteCfgRepo{cfg: &entity.SiteConfig{}}}
	got = s2.LatestVersion(ctx, 0, 0)
	if got.VersionCode != 1 || got.VersionName != "1.0.0" {
		t.Fatalf("无生效版本应兜底 v1.0，got v=%d %s", got.VersionCode, got.VersionName)
	}
}

// TestVersionNameLess 版本号（点分数字）比较：和前端 compareVersionNames 同口径（缺位按 0）。
func TestVersionNameLess(t *testing.T) {
	cases := []struct {
		a, b string
		want bool
	}{
		{"1.1.9", "1.2.0", true},
		{"1.2.0", "1.2.0", false},
		{"1.2.1", "1.2.0", false},
		{"1.2", "1.2.0", false},
		{"1.10.0", "1.9.9", false},
		{"v1.0.0", "1.0.1", true},
		{"abc", "1.2.0", false}, // 解析不了不判
		{"1.2.0", "", false},
	}
	for _, c := range cases {
		if got := versionNameLess(c.a, c.b); got != c.want {
			t.Fatalf("versionNameLess(%q,%q)=%v want %v", c.a, c.b, got, c.want)
		}
	}
}

// TestCreateVersionRejectsLowerVersionName 「版本号不能小于当前渠道版本」（2026-12-28 用户）。
func TestCreateVersionRejectsLowerVersionName(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{latest: &entity.AppVersion{VersionCode: 1234, VersionName: "1.2.0"}}
	s := &ManageService{versions: repo}
	err := s.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1235, VersionName: "1.1.9", ApkUrl: "https://x/a.apk",
	})
	if !errors.Is(err, domain.ErrInvalidArgument) {
		t.Fatalf("版本号小于当前渠道版本应被拒，got %v", err)
	}
	// 相等（1.2.0）允许 —— 只要求「不能小于」
	repo2 := &fakeVersionRepo{latest: &entity.AppVersion{VersionCode: 1234, VersionName: "1.2.0"}}
	s2 := &ManageService{versions: repo2}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1235, VersionName: "1.2.0", ApkUrl: "https://x/a.apk",
	}); err != nil {
		t.Fatalf("版本号相等应允许，got %v", err)
	}
}
