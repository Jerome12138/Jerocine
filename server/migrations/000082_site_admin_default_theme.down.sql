-- 回滚 000082: 移除站点级后台默认主题列。
ALTER TABLE site_config
    DROP COLUMN admin_default_theme;
