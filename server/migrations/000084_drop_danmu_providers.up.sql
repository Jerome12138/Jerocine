-- 000084 删掉弹幕平台白名单列: danmu_providers 随旧的分段点播链路下线后已无任何消费方
-- (聚合弹幕按标题匹配, 不按平台过滤; 后台只保留弹幕总开关 danmu_enabled)。
ALTER TABLE site_config DROP COLUMN danmu_providers;
