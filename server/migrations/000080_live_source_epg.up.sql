-- 000080 直播源 EPG（节目单）地址（2026-12-03 EPG 方案）
-- 编号说明：000079 预留给 FLV 阶段 1 的 live_source_kind（咪咕内置源），避免冲突。
-- 只加列，不做任何存量数据写入：epg_url 默认空 => 存量源行为完全不变（无 EPG 即无节目单）。
ALTER TABLE live_source
  ADD COLUMN epg_url VARCHAR(512) NOT NULL DEFAULT '' COMMENT 'XMLTV 节目单地址(空=不拉节目单)';
