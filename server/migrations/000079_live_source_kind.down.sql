DELETE FROM live_source WHERE kind = 1 AND name = '咪咕直播';
ALTER TABLE live_source DROP COLUMN kind;
