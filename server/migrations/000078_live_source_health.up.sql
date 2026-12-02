-- 000078 直播源健康度阶梯停用（2026-12-02 方案一）
-- 1 次失败停 30 分钟 -> 2 次停 24 小时 -> >=3 次长期停用；成功清零；管理端可一键恢复。
ALTER TABLE live_source
  ADD COLUMN fail_streak    INT    NOT NULL DEFAULT 0 COMMENT '连续失败次数',
  ADD COLUMN disabled_until BIGINT NOT NULL DEFAULT 0 COMMENT '停用截止(ms, 0=未停用)',
  ADD COLUMN last_fail_at   BIGINT NOT NULL DEFAULT 0 COMMENT '最近失败时刻(ms, 排障用)',
  ADD KEY idx_live_source_usable (state, disabled_until);
