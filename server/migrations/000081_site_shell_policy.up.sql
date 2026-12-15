-- 000081 壳默认策略（M4 / 规格 §5.7 远端壳默认开关）。
-- 语义: shell_default 空串=auto（沿用现有设备探针），web / native 为强制；
--       shell_native_percent 是 native 分桶百分比（0..100），仅在 auto 下生效。
-- 两列都是**灰度参数**，实体上 json:"-"，不经 GET /config/site 公开下发；
-- 管理端读写在独立端点（M4 Task 21+）。
ALTER TABLE site_config
    ADD COLUMN shell_default VARCHAR(16) NOT NULL DEFAULT '' COMMENT '壳默认策略: 空=auto / web / native',
    ADD COLUMN shell_native_percent INT NOT NULL DEFAULT 0 COMMENT 'native 分桶百分比 0..100';