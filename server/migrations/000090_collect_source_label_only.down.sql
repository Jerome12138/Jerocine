-- 回滚 000090: 恢复 sub_label 列（把 label 的内容搬回 sub_label，label 清空）。
ALTER TABLE collect_source
  ADD COLUMN sub_label VARCHAR(32) NOT NULL DEFAULT '' COMMENT '副标签(如 高清/播放快/香港加速)' AFTER label;

UPDATE collect_source SET sub_label = label, label = '';
