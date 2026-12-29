-- 000090 采集源标签口径收敛（2026-12-29）:
-- 标签只保留「画质 / 线路说明」这一层信息（高清 / 播放快/高清 / 香港加速 / 720P），列名 label；
-- 外部站给的线路名（蓝光3 / FF线路 / LZ线路 …）不入库。删掉 000089 加上的 sub_label。
UPDATE collect_source SET label = sub_label WHERE sub_label <> '';

ALTER TABLE collect_source DROP COLUMN sub_label;
