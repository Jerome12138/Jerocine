-- 000079 直播源类型（FLV/咪咕阶段 1，2026-12-03）
-- kind 0 = m3u 播放列表（现状，url 存 http 地址）
--      1 = 咪咕内置（url 存 vomsID，空 = 用默认根；频道由频道树接口拉取）
ALTER TABLE live_source
  ADD COLUMN kind TINYINT NOT NULL DEFAULT 0 COMMENT '0=m3u播放列表 1=咪咕内置';

-- 内置一条咪咕源，**默认停用**：老客户端收到 migu:// 会直接报错，
-- 必须等两壳都升到支持版本后在后台一键启用（见方案 §4.5）。
--
-- ⚠ 列清单里**不能出现 epg_url**：该列由 000080 才创建，而迁移按编号升序执行（79 先跑）。
-- 带上它会报 Error 1054；更糟的是上面的 ADD COLUMN 是 DDL（隐式提交、不回滚），
-- 重跑时会改报 1060 Duplicate column，把发版永久卡死在这个编号上。
-- epg_url 是 NOT NULL DEFAULT ''，省略即取默认值。
INSERT INTO live_source (name, url, remark, sort, state, kind, fail_streak, disabled_until, last_fail_at, created_at, updated_at)
SELECT '咪咕直播', '', '咪咕内置频道树（默认停用，需升级 App 后启用）', 80, 1, 1, 0, 0, 0,
       UNIX_TIMESTAMP() * 1000, UNIX_TIMESTAMP() * 1000
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM live_source WHERE kind = 1 AND name = '咪咕直播');
