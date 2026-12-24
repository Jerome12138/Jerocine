-- 回滚 000084: 恢复弹幕平台白名单列(空 = 未开放任何平台; 回滚后列值不再有数据)。
ALTER TABLE site_config
    ADD COLUMN danmu_providers JSON NULL COMMENT '启用的弹幕平台白名单, 如 ["bilibili","tencent","iqiyi","youku"]; 空=未开放任何平台';
