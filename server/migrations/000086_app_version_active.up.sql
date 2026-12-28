-- 000086 APK 版本「生效 / 失效」状态（2026-12-28）。
-- 语义：active=1 生效、0 失效；每个 (channel + 灰度白名单) 组同一时间只允许 1 条生效。
-- 默认：发布新版本时新版本生效、同组旧版本自动失效（服务层 CreateVersion / SetVersionActive 维护）；
-- 手动可把失效的旧版本重新设为生效（同组其余自动失效）。已发布的版本不再允许删除。
-- 初始数据：每条 (channel + 名单) 组里 version_code 最大的那条置为生效。
ALTER TABLE app_version
    ADD COLUMN active TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否生效: 1生效/0失效（每 channel+白名单 组仅 1 条生效）';

UPDATE app_version SET active = 0;

UPDATE app_version AS v
    JOIN (
        SELECT channel, MAX(version_code) AS mc
        FROM (SELECT channel, whitelist, version_code FROM app_version) AS x
        GROUP BY channel, COALESCE(CAST(whitelist AS CHAR(1000)), '[]')
    ) AS g ON v.channel = g.channel AND v.version_code = g.mc
    SET v.active = 1;