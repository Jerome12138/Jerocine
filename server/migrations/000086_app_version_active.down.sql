-- 回滚 000086: 移除 APK 版本的生效/失效状态列。
ALTER TABLE app_version
    DROP COLUMN active;