-- 000082 站点级「后台默认主题」: 管理后台里"未自行切换过主题"的用户默认用哪套主题。
-- 取值 dark(默认) / light；只有管理后台认这两套（前台强制暗色，见 web useTheme.syncThemeSurface）。
ALTER TABLE site_config
    ADD COLUMN admin_default_theme VARCHAR(16) NOT NULL DEFAULT 'dark' COMMENT '后台默认主题: dark / light';
