-- V30：计划保存与提醒开启分离
--
-- reminder_enabled = 1：按排期正常提醒（存量计划与已有插入逻辑的默认值）；
-- reminder_enabled = 0：计划已保存但未启用，不生成任何待服剂次，也不会触发提醒。
--
-- 不复用 paused_at：暂停是"曾经启用、暂时停一下"，恢复时会保留暂停期间的跳过记录；
-- 未启用是"还没开始提醒"，两者在列表上的文案与操作都不同，混用会让状态无法自洽。
ALTER TABLE medication_plans
  ADD COLUMN reminder_enabled TINYINT(1) NOT NULL DEFAULT 1 AFTER paused_at;
