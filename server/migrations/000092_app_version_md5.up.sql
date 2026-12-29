-- 000092 app_version.md5（2026-12-29）。
-- APK 文件 MD5（小写 32 位十六进制）。安卓端「复用已下载的缓存包」前拿它校验：
-- 本地缓存文件字节与线上这一版对得上才允许跳过重新下载；对不上就重新下载。
-- 空串 = 未知（老记录，客户端退回「versionCode + 签名」校验）。
ALTER TABLE app_version
    ADD COLUMN md5 VARCHAR(32) NOT NULL DEFAULT '' COMMENT 'APK 文件 MD5(小写32位); 空=未知' AFTER apk_url;
