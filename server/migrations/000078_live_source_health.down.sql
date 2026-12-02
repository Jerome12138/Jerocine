ALTER TABLE live_source
  DROP KEY idx_live_source_usable,
  DROP COLUMN last_fail_at,
  DROP COLUMN disabled_until,
  DROP COLUMN fail_streak;
