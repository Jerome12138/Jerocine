package service

import (
	"context"
	"strings"
	"time"

	"server/internal/bloburl"
	"server/internal/cache"
	"server/internal/domain"
	"server/internal/domain/entity"
	"server/internal/domain/repository"
)

// ConfigService 公开配置读取(站点配置 / APK 版本), 带缓存。
type ConfigService struct {
	siteCfg  repository.SiteConfigRepository
	versions repository.AppVersionRepository
}

func NewConfigService(siteCfg repository.SiteConfigRepository, versions repository.AppVersionRepository) *ConfigService {
	return &ConfigService{siteCfg: siteCfg, versions: versions}
}

func (s *ConfigService) SiteConfig(ctx context.Context) (*entity.SiteConfig, error) {
	v, _, err := cache.GetOrLoad(ctx, cache.KeyCfgSite, time.Hour, func(ctx context.Context) (*entity.SiteConfig, bool, error) {
		c, err := s.siteCfg.Get(ctx)
		if err != nil {
			return nil, false, err
		}
		return c, true, nil
	})
	if v != nil {
		// blob 对外基址随公开配置下发(前端解析路径模式 blob 前缀用); 非 DB 列, 每次回填。
		v.FileBase = bloburl.Base()
	}
	return v, err
}

// LatestVersion 取某渠道最新版本; 不存在则兜底一个 v1.0(契约要求不报错)。
//
// <p>**灰度白名单**（`whitelist`，用户 ID 列表）：非空时只有名单内的登录用户能看到这条版本 ——
// 这正是"先给指定账号验证、再放全量"的语义；匿名用户拿不到。名单为空 = 全量可见（日常发版）。
//
// <p>看不见时回落**兜底 v1.0** 而不是报错：客户端拿 versionCode 与自身比较，
// 兜底值必然更小 ⇒ 不提示更新；返回错误会让客户端把"检查更新"整个当失败。
func (s *ConfigService) LatestVersion(ctx context.Context, channel int8, uid int64) *VersionInfo {
	v, err := s.versions.Latest(ctx, channel)
	pol := s.shellPolicy(ctx)
	if err == nil && v != nil && !versionVisibleTo(v, uid) {
		v = nil // 命中白名单但本用户不在名单里 → 按"没有可用版本"处理
	}
	if err != nil || v == nil {
		if err != nil && err != domain.ErrNotFound {
			// 真错误也兜底, 避免客户端升级检查 500
		}
		return &VersionInfo{
			AppVersion:  &entity.AppVersion{Channel: channel, VersionCode: 1, VersionName: "1.0.0"},
			ShellPolicy: pol,
		}
	}
	return &VersionInfo{AppVersion: absolutizeAPK(ctx, s.siteCfg, v), ShellPolicy: pol}
}

// absolutizeAPK 把 `apkUrl` 补成**绝对 URL**（2026-12-15 审查修正）。
//
// <p>为什么必须：管理端上传走的 `BlobStore.Save` 落的是 `apk/<文件名>` 裸 key，出参按
// `BLOB_BASE_URL` 拼 —— 该基址可能是根相对（`/filestore/`），于是库里/响应里出现
// `/filestore/apk/x.apk`。而客户端下载用 OkHttp，**相对 URL 直接抛 IllegalArgumentException**，
// 表现为"点了立即更新没反应"。
//
// <p>补法：已经是绝对 URL（或无法判断时）原样返回；根相对用站点域名补齐。
// 站点域名也没配就保持原样（客户端侧还有一层兜底解析）。
func absolutizeAPK(ctx context.Context, siteCfg repository.SiteConfigRepository, v *entity.AppVersion) *entity.AppVersion {
	if v == nil {
		return v
	}
	if !apkNeedsDomain(v.ApkUrl) {
		return absolutizeAPKWith(v, "")
	}
	return absolutizeAPKWith(v, siteDomainForAPK(ctx, siteCfg))
}

// apkNeedsDomain apkUrl 是否还缺站点域名（空白 / 已是绝对地址 / 解析后不是根相对 → 不需要）。
func apkNeedsDomain(raw string) bool {
	u := strings.TrimSpace(raw)
	if u == "" || strings.Contains(u, "://") {
		return false
	}
	if !strings.HasPrefix(u, "/") {
		u = bloburl.Resolve(u) // 裸 key（如 apk/x.apk）：先交给 bloburl 拼基址
	}
	return strings.HasPrefix(u, "/")
}

// siteDomainForAPK 取一次「站点域名」并规范成可拼前缀的形式（补 https、去尾斜杠）。
// 未配置 / 读失败 → ""（调用方保持根相对，客户端侧还有一层兜底）。
func siteDomainForAPK(ctx context.Context, siteCfg repository.SiteConfigRepository) string {
	if siteCfg == nil {
		return ""
	}
	c, err := siteCfg.Get(ctx)
	if err != nil || c == nil {
		return ""
	}
	domain := strings.TrimRight(strings.TrimSpace(c.Domain), "/")
	if domain != "" && !strings.Contains(domain, "://") {
		domain = "https://" + domain
	}
	return domain
}

// absolutizeAPKWith 用**已经取好的域名**做绝对化：给批量出参用（一次查询复用，见 ListVersions），
// 避免「每行一条 site_config 查询」的 N+1。domain 为空 = 不补域名（保持根相对）。
func absolutizeAPKWith(v *entity.AppVersion, domain string) *entity.AppVersion {
	if v == nil {
		return v
	}
	u := strings.TrimSpace(v.ApkUrl)
	if u == "" || strings.Contains(u, "://") {
		return v
	}
	if !strings.HasPrefix(u, "/") {
		u = bloburl.Resolve(u)
	}
	if strings.HasPrefix(u, "/") && domain != "" {
		u = domain + u
	}
	if u == v.ApkUrl {
		return v
	}
	cp := *v // 不要就地改实体：调用方可能复用（实体同时被管理端读取）
	cp.ApkUrl = u
	return &cp
}
