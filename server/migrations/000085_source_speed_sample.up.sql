-- 000085 采集源测速样本(每次测速一条, 近 30 天滚动保留):
-- 用途: 计算每源延时 P90(采集源管理页标记), 供源质量评估。
-- kind: api=服务端测采集 / play=浏览器端测播放 / app=安卓播放器源测速。
-- 保留: 由健康巡检(每小时)顺带清理 created_at < now-30d 的旧样本。
CREATE TABLE IF NOT EXISTS source_speed_sample (
  id         BIGINT   NOT NULL AUTO_INCREMENT PRIMARY KEY,
  source_id  VARCHAR(64) NOT NULL,
  kind       VARCHAR(16) NOT NULL DEFAULT '',
  ok         TINYINT(1) NOT NULL DEFAULT 0,
  latency_ms BIGINT   NOT NULL DEFAULT 0,
  -- 分辨率(如 1920x1080): 仅安卓播放器源测速(app)从其 master 清单 RESOLUTION 解析; 其余 kind 缺省空串。
  resolution VARCHAR(16) NOT NULL DEFAULT '',
  created_at BIGINT   NOT NULL DEFAULT 0,
  KEY idx_source_speed_sample_source_time (source_id, created_at),
  KEY idx_source_speed_sample_time (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;