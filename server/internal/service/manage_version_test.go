package service

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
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

	if _, _, err := s.UploadApk(context.Background(), "evil.html", zipHead); err == nil {
		t.Fatal("非 .apk 后缀必须被拒")
	}
	if _, _, err := s.UploadApk(context.Background(), "a.apk", []byte("<html>hi")); err == nil {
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

	got, md5, err := s.UploadApk(context.Background(), "Jerocine-TV-v1.2.0(1234).apk", zipHead)
	if err != nil {
		t.Fatalf("带括号的发版包名应能上传，got err=%v", err)
	}
	if got != "/filestore/apk/Jerocine-TV-v1.2.0(1234).apk" {
		t.Fatalf("返回地址 = %q", got)
	}
	// 2026-12-29：上传时现算 md5（小写 32 位十六进制），给管理端随建版本记录提交
	if md5 != md5HexBytes(zipHead) || len(md5) != 32 {
		t.Fatalf("md5 = %q, want %q", md5, md5HexBytes(zipHead))
	}
	if _, err := os.Stat(filepath.Join(dir, "apk", "Jerocine-TV-v1.2.0(1234).apk")); err != nil {
		t.Fatalf("文件没落盘: %v", err)
	}
}

// TestCreateVersionDeactivatesSameGroupOldActive 发新版本 → 同 (渠道+灰度名单) 组旧的生效版本自动失效（2026-12-28）。
//
// 组 = channel + 灰度白名单（按集合比，顺序/空白无关）；别的名单组的生效版本不受影响。
// 新发布的版本默认 active=true（否则发完没人能收到更新）。
// 注意：2026-12-28 起全量渠道（stable）不能配名单，所以「同渠道不同名单组」只存在于 beta。
func TestCreateVersionDeactivatesSameGroupOldActive(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 10, Channel: 0, Whitelist: entity.StringSlice{}, Active: true, VersionName: "1.2.0", VersionCode: 1200},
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

	// beta 带名单：只顶掉同名单组（11）的生效版本，不同名单组（12）不受影响
	repo2 := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 11, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.2.5", VersionCode: 1250},
		{Id: 12, Channel: 1, Whitelist: entity.StringSlice{"10002"}, Active: true, VersionName: "1.2.5", VersionCode: 1250},
	}}
	s2 := &ManageService{versions: repo2}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		Channel: 1, VersionCode: 1301, VersionName: "1.3.1", ApkUrl: "https://x/a.apk",
		Whitelist: entity.StringSlice{" 10001 "}, // 空白/顺序不影响同组判定
	}); err != nil {
		t.Fatalf("CreateVersion(white): %v", err)
	}
	if len(repo2.deactivated) != 1 || repo2.deactivated[0] != 11 {
		t.Fatalf("应只让同名单组（10001）的 11 失效，got %v", repo2.deactivated)
	}
}

// TestCreateVersionRejectsWhitelistOnStableChannel 全量渠道（stable）不允许配灰度名单（2026-12-28 用户）。
//
// 渠道 0 本就对所有客户端可见，带名单只会在「同渠道同名单只 1 条生效」的组规则下把同渠道劈成互不可见的几组；
// 灰度只在 beta 渠道做。beta 带名单照旧允许。
func TestCreateVersionRejectsWhitelistOnStableChannel(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{}
	s := &ManageService{versions: repo}
	err := s.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk",
		Whitelist: entity.StringSlice{"10001"},
	})
	if !errors.Is(err, domain.ErrInvalidArgument) {
		t.Fatalf("全量渠道带名单应被拒（ErrInvalidArgument），got %v", err)
	}
	if len(repo.created) != 0 {
		t.Fatal("被拒绝时不能落库")
	}

	repo2 := &fakeVersionRepo{}
	s2 := &ManageService{versions: repo2}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		Channel: 1, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk",
		Whitelist: entity.StringSlice{"10001"},
	}); err != nil {
		t.Fatalf("灰度渠道带名单应允许，got %v", err)
	}
}

// TestCreateVersionRejectsEmptyWhitelistOnBetaChannel 灰度渠道（beta）**必须有白名单**（2026-12-28 用户）。
//
// 灰度发布就是「只给名单内的登录用户看」；空名单等于不经白名单直接全量 —— 那是 stable 的语义。
func TestCreateVersionRejectsEmptyWhitelistOnBetaChannel(t *testing.T) {
	ctx := context.Background()
	for _, wl := range []entity.StringSlice{nil, {}, {"  "}} {
		repo := &fakeVersionRepo{}
		s := &ManageService{versions: repo}
		err := s.CreateVersion(ctx, &entity.AppVersion{
			Channel: 1, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk",
			Whitelist: wl,
		})
		if !errors.Is(err, domain.ErrInvalidArgument) {
			t.Fatalf("beta 空名单（%v）应被拒（ErrInvalidArgument），got %v", wl, err)
		}
		if len(repo.created) != 0 {
			t.Fatal("被拒绝时不能落库")
		}
	}
}

// TestCreateVersionStableDeactivatesLowerGray 全量渠道出现更高/同号版本后，灰度渠道里版本号更低或同号的生效版本自动失效。
//
// 2026-12-28 追加：同号的稳定版本发布后灰度也自动失效（同号时全量优先于灰度）。
// 方向单向：只有 stable 顶得掉 beta；只有版本号**大于**全量版本的灰度版本保留；
// beta 发版不会顶掉 stable 的全量版本。
func TestCreateVersionStableDeactivatesLowerGray(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 30, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.2.9", VersionCode: 1290},
		{Id: 31, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.3.0", VersionCode: 1300}, // 与全量同版本号同构建号 → 全量优先，失效
		{Id: 32, Channel: 1, Whitelist: entity.StringSlice{"10002"}, Active: true, VersionName: "1.3.0", VersionCode: 1310}, // 同版本号、构建号更大 → 保留
	}}
	s := &ManageService{versions: repo}
	if err := s.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk",
	}); err != nil {
		t.Fatalf("CreateVersion(stable): %v", err)
	}
	// 30（更低）与 31（同号）都失效，只剩 32（更高）
	if len(repo.deactivated) != 2 || repo.deactivated[0] != 30 || repo.deactivated[1] != 31 {
		t.Fatalf("版本号更低/同号的灰度版本 30、31 都应失效，got %v", repo.deactivated)
	}

	// beta 发版不顶 stable 的全量版本（只按组顶掉同名单的 beta 旧版）
	repo2 := &fakeVersionRepo{actives: []entity.AppVersion{
		{Id: 40, Channel: 0, Whitelist: entity.StringSlice{}, Active: true, VersionName: "1.2.0", VersionCode: 1200},
		{Id: 41, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.2.0", VersionCode: 1200},
	}}
	s2 := &ManageService{versions: repo2}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{
		Channel: 1, VersionCode: 1201, VersionName: "1.2.1", ApkUrl: "https://x/a.apk",
		Whitelist: entity.StringSlice{"10001"},
	}); err != nil {
		t.Fatalf("CreateVersion(beta): %v", err)
	}
	if len(repo2.deactivated) != 1 || repo2.deactivated[0] != 41 {
		t.Fatalf("beta 发版只顶同名单组（41），不能顶掉 stable 的 40，got %v", repo2.deactivated)
	}
}

// TestCreateVersionStableDeactivatesGrayByVersionNameThenCode 全量顶灰度按「版本号 + 构建号」一起判
// （2026-12-28 用户：所有判断版本的地方都基于这两个字段）：先比版本号，版本号相同才比构建号。
func TestCreateVersionStableDeactivatesGrayByVersionNameThenCode(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		// 版本号更小、构建号更大 → 仍然比全量旧 → 失效
		{Id: 60, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.2.9", VersionCode: 1350},
		// 版本号相同、构建号更大 → 比全量新 → 保留
		{Id: 61, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.3.0", VersionCode: 1301},
		// 版本号更大 → 保留（哪怕构建号更小）
		{Id: 62, Channel: 1, Whitelist: entity.StringSlice{"10002"}, Active: true, VersionName: "1.4.0", VersionCode: 1200},
	}}
	s := &ManageService{versions: repo}
	if err := s.CreateVersion(ctx, &entity.AppVersion{
		Channel: 0, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/a.apk",
	}); err != nil {
		t.Fatalf("CreateVersion(stable): %v", err)
	}
	if len(repo.deactivated) != 1 || repo.deactivated[0] != 60 {
		t.Fatalf("只有版本号更小的 60 应失效（同号更大构建号的 61、版本号更大的 62 保留），got %v", repo.deactivated)
	}
}

// TestSetVersionActiveStableDeactivatesLowerGray 手动把一条 stable 版本设为生效时，同样把更低或同号的灰度版本顶失效。
func TestSetVersionActiveStableDeactivatesLowerGray(t *testing.T) {
	ctx := context.Background()
	stable := &entity.AppVersion{Id: 50, Channel: 0, VersionName: "1.3.0", VersionCode: 1300, Active: false}
	repo := &fakeVersionRepo{
		byID: map[int64]*entity.AppVersion{50: stable},
		actives: []entity.AppVersion{
			{Id: 51, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.2.9", VersionCode: 1290},
			{Id: 52, Channel: 1, Whitelist: entity.StringSlice{"10001"}, Active: true, VersionName: "1.4.0", VersionCode: 1400},
			{Id: 53, Channel: 1, Whitelist: entity.StringSlice{"10002"}, Active: true, VersionName: "1.3.0", VersionCode: 1300}, // 同版本号同构建号 → 全量优先
		},
	}
	s := &ManageService{versions: repo}
	if err := s.SetVersionActive(ctx, 50, true); err != nil {
		t.Fatalf("SetVersionActive(true): %v", err)
	}
	// 51（更低）与 53（同号）失效，52（1400）保留
	if len(repo.deactivated) != 2 || repo.deactivated[0] != 51 || repo.deactivated[1] != 53 {
		t.Fatalf("版本号更低/同号的灰度版本 51、53 都应失效（1400 的 52 保留），got %v", repo.deactivated)
	}
}

// TestSetVersionActiveRequiresNoActiveInGroup 手动 生效/失效（2026-12-28，同日晚间收紧）：
// 设为生效前**该 (channel + 灰度名单) 组里不能有生效版本** —— 有就拒（ErrVersionActiveExists，
// 让操作者先把当前生效的设为失效），不默默把同组旧的顶失效；别的组不受影响。
// 设为失效 → 只置自己。
func TestSetVersionActiveRequiresNoActiveInGroup(t *testing.T) {
	ctx := context.Background()
	old := &entity.AppVersion{Id: 20, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: false}
	repo := &fakeVersionRepo{
		byID: map[int64]*entity.AppVersion{
			20: old,
			21: {Id: 21, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: true},
		},
		actives: []entity.AppVersion{
			{Id: 21, Channel: 0, Whitelist: entity.StringSlice{"10001"}, Active: true}, // 同组当前生效
			{Id: 22, Channel: 0, Whitelist: entity.StringSlice{}, Active: true},        // 别的组
		},
	}
	s := &ManageService{versions: repo}
	if err := s.SetVersionActive(ctx, 20, true); !errors.Is(err, domain.ErrVersionActiveExists) {
		t.Fatalf("同组已有生效版本时应拒（ErrVersionActiveExists），got %v", err)
	}
	if len(repo.activated) != 0 || len(repo.deactivated) != 0 {
		t.Fatalf("被拒时不得改动任何记录: act=%v deact=%v", repo.activated, repo.deactivated)
	}

	// 把当前生效的 21 先设为失效 → 再让 20 生效就能成功
	if err := s.SetVersionActive(ctx, 21, false); err != nil {
		t.Fatalf("SetVersionActive(21,false): %v", err)
	}
	repo.actives = []entity.AppVersion{{Id: 22, Channel: 0, Whitelist: entity.StringSlice{}, Active: true}}
	if err := s.SetVersionActive(ctx, 20, true); err != nil {
		t.Fatalf("组里无生效版本时应允许生效: %v", err)
	}
	if len(repo.activated) != 1 || repo.activated[0] != 20 {
		t.Fatalf("应把 20 置生效，got %v", repo.activated)
	}
	if len(repo.deactivated) != 1 || repo.deactivated[0] != 21 {
		t.Fatalf("只应失效过 21（被拒时无操作），got %v", repo.deactivated)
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

// TestSetVersionActiveAlreadyActiveSelfIsNoop 对已经是生效的那条再点「生效」不报冲突（自己不算「已有生效」）。
func TestSetVersionActiveAlreadyActiveSelfIsNoop(t *testing.T) {
	repo := &fakeVersionRepo{
		byID:    map[int64]*entity.AppVersion{30: {Id: 30, Channel: 0, Active: true}},
		actives: []entity.AppVersion{{Id: 30, Channel: 0, Active: true}},
	}
	s := &ManageService{versions: repo}
	if err := s.SetVersionActive(context.Background(), 30, true); err != nil {
		t.Fatalf("自己已是生效不应报冲突: %v", err)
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

// TestLatestVersionPicksByVersionNameThenCode 下发取最大也是「版本号 + 构建号」一起判（2026-12-28）：
// 同一个用户能看到多个生效版本时（比如同属多个 beta 名单组），取版本号大的；版本号相同再比构建号。
func TestLatestVersionPicksByVersionNameThenCode(t *testing.T) {
	ctx := context.Background()
	repo := &fakeVersionRepo{actives: []entity.AppVersion{
		// 构建号更大但版本号更小 → 不算更新
		{Id: 71, Channel: 1, VersionCode: 1400, VersionName: "1.2.9", ApkUrl: "https://x/a.apk", Active: true,
			Whitelist: entity.StringSlice{"10001"}},
		// 版本号更大 → 取它
		{Id: 72, Channel: 1, VersionCode: 1300, VersionName: "1.3.0", ApkUrl: "https://x/b.apk", Active: true,
			Whitelist: entity.StringSlice{"10001"}},
		// 同版本号、构建号更大 → 胜出
		{Id: 73, Channel: 1, VersionCode: 1301, VersionName: "1.3.0", ApkUrl: "https://x/c.apk", Active: true,
			Whitelist: entity.StringSlice{"10001"}},
	}}
	s := &ConfigService{versions: repo, siteCfg: &fakeSiteCfgRepo{cfg: &entity.SiteConfig{Domain: "https://x"}}}
	if got := s.LatestVersion(ctx, 1, 10001); got.Id != 73 {
		t.Fatalf("应取版本号最大且同号构建号最大的 73，got id=%d", got.Id)
	}
}

// TestLatestVersionPicksActiveVisible 公开面的版本下发（2026-12-28 active 语义）：
// 只看生效记录；筛掉对该用户不可见的（非空名单+不在名单里）；剩下的取最大的（版本号+构建号一起判）。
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

// TestCreateVersionMd5 md5 校验（2026-12-29）：写了就必须是 32 位十六进制（写错会让客户端
// 缓存校验永远不过 → 每次都重新下载）；大小写不敏感（统一存小写）；空 = 未知，允许（老记录）。
func TestCreateVersionMd5(t *testing.T) {
	ctx := context.Background()
	okMd5 := "098f6bcd4621d373cade4e832627b4f6"

	// 写错（长度/非十六进制）→ 拒
	for _, bad := range []string{"abc", "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz", "098f6bcd4621d373cade4e832627b4f"} {
		s := &ManageService{versions: &fakeVersionRepo{latestErr: domain.ErrNotFound}}
		err := s.CreateVersion(ctx, &entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "https://x/a.apk", Md5: bad})
		if !errors.Is(err, domain.ErrInvalidArgument) {
			t.Fatalf("md5=%q 应被拒（ErrInvalidArgument），实际 %v", bad, err)
		}
	}

	// 大写统一成小写
	s := &ManageService{versions: &fakeVersionRepo{latestErr: domain.ErrNotFound}}
	v := &entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "https://x/a.apk", Md5: "  " + strings.ToUpper(okMd5) + " "}
	if err := s.CreateVersion(ctx, v); err != nil {
		t.Fatalf("合法 md5 应放行，实际 %v", err)
	}
	if v.Md5 != okMd5 {
		t.Fatalf("md5 应裁空白并转小写，实际 %q", v.Md5)
	}

	// 空 = 未知，允许（老记录/手工补录）
	s2 := &ManageService{versions: &fakeVersionRepo{latestErr: domain.ErrNotFound}}
	if err := s2.CreateVersion(ctx, &entity.AppVersion{VersionCode: 1208, VersionName: "1.2.0", ApkUrl: "https://x/a.apk"}); err != nil {
		t.Fatalf("md5 为空应放行（选填），实际 %v", err)
	}
}
