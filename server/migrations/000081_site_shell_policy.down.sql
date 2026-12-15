-- 回滚 000081: 移除壳默认策略两列。
ALTER TABLE site_config
    DROP COLUMN shell_default,
    DROP COLUMN shell_native_percent;