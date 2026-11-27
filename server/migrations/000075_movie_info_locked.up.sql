-- 000075 元数据"我们改写过的行"标记位（2026-11-27 用户要求）
--
-- 口径：本地**主动改写**过影片元数据的行置 info_locked=1，之后采集 upsert 不再覆盖这些列。
-- 目前我们只会改一列 —— 年份（年份核实任务 SetYear）；db_id / db_score 有各自的规则
-- （源站只兜底），我们从不改写片名/简介/演职员，所以那些列不保护、继续跟随源站。
-- 单一标志位而非逐列溯源：够用、可回滚，未锁定的行(默认 0)行为完全不变。

ALTER TABLE movie
  ADD COLUMN info_locked TINYINT NOT NULL DEFAULT 0
    COMMENT '1=元数据由本地改写（当前仅年份），采集 upsert 不覆盖其已有值';