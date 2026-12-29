-- 回滚 000089: 移除采集源标签列。
ALTER TABLE collect_source
  DROP COLUMN sub_label,
  DROP COLUMN label;
