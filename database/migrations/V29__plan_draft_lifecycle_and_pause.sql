-- V29：草稿生命周期 + 计划暂停
-- 1) plan_imports：草稿从"只增不改的原始资料"升级为有生命周期的对象。
--    PENDING   提取/手填后等待用户核对（列表可见，可继续编辑、可丢弃）
--    CONFIRMED 已核对并生成计划或计划码（不再出现在待核对列表）
--    DISCARDED 用户主动丢弃或超过 7 天未确认被自动清理（数据已脱敏）
--    历史数据回填：confirmed_result 有值的本来就是确认过的。
ALTER TABLE plan_imports
  ADD COLUMN status VARCHAR(24) NOT NULL DEFAULT 'PENDING' AFTER purpose,
  ADD COLUMN discarded_at DATETIME NULL;
UPDATE plan_imports SET status = 'CONFIRMED' WHERE confirmed_result IS NOT NULL;
ALTER TABLE plan_imports ADD CONSTRAINT chk_plan_import_status
  CHECK (status IN ('PENDING', 'CONFIRMED', 'DISCARDED'));

-- 2) medication_plans：暂停标记。
--    不给 status 加新值（不动既有 CHECK 约束），用独立列表达：
--    paused_at IS NULL = 正常排期；非 NULL = 已暂停（未来待服任务已作废，恢复时重新排期）。
ALTER TABLE medication_plans ADD COLUMN paused_at DATETIME NULL;
