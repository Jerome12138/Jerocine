-- 000089 采集源标签（ncat 等来源站对源线路的标记, 2026-12-29）:
--   label     主标签（如「蓝光3」「FF线路」「LZ线路」）
--   sub_label 副标签（如「高清」「播放快/高清」「香港加速」「720P」）
-- 后台采集源页展示且可编辑; 公开接口 sources[].label 下发。
-- 注: 同一天 000090 已把口径收敛为「只留线路说明一层」—— sub_label 的内容搬进 label 后删列，
-- 所以本迁移里 label 填的线路名（蓝光3 / FF线路 …）只是过场，最终库里只剩 sub_label 那层。
ALTER TABLE collect_source
  ADD COLUMN label     VARCHAR(32) NOT NULL DEFAULT '' COMMENT '标签(如 蓝光3/FF线路)',
  ADD COLUMN sub_label VARCHAR(32) NOT NULL DEFAULT '' COMMENT '副标签(如 高清/播放快/香港加速)';

-- 按 ncat 线路标记回填（m3u8 域名一一核对；4K 线路为签名 CDN 非采集站, 无对应源）
UPDATE collect_source SET label = '大陆专用', sub_label = '高清'       WHERE id = 'src_xg';
UPDATE collect_source SET label = 'SLL线路',  sub_label = '高清'       WHERE id = 'src_360';
UPDATE collect_source SET label = 'FF线路',   sub_label = '播放快/高清' WHERE id = 'src_ff';
UPDATE collect_source SET label = '蓝光1',    sub_label = '香港加速'   WHERE id = 'src_bf';
UPDATE collect_source SET label = 'HN线路',   sub_label = '中国大陆加速' WHERE id = 'src_hn';
UPDATE collect_source SET label = '蓝光9',    sub_label = '香港加速'   WHERE id = 'src_js';
UPDATE collect_source SET label = '蓝光',     sub_label = '高清'       WHERE id = 'src_tt';
UPDATE collect_source SET label = '蓝光3',    sub_label = '高清'       WHERE id = 'src_yz';
UPDATE collect_source SET label = '蓝光7',    sub_label = '高清'       WHERE id = 'src_hh';
UPDATE collect_source SET label = 'LZ线路',   sub_label = '标清'       WHERE id = 'src_lz';
UPDATE collect_source SET label = 'XL线路',   sub_label = '播放快'     WHERE id = 'src_xl';
UPDATE collect_source SET label = 'SB线路',   sub_label = '播放快'     WHERE id = 'src_sb';
UPDATE collect_source SET label = '蓝光4',    sub_label = '高清'       WHERE id = 'src_sn';
UPDATE collect_source SET label = 'WJ线路',   sub_label = '720P'       WHERE id = 'src_wj';
UPDATE collect_source SET label = 'IK线路',   sub_label = '高清'       WHERE id = 'src_ikun';
UPDATE collect_source SET label = 'JY线路',   sub_label = '高清'       WHERE id = 'src_jy';
UPDATE collect_source SET label = 'GS线路',   sub_label = '高清'       WHERE id = 'src_gs';
