-- 家属代录用药计划时的提醒选择，以及草稿对核对结果的保存。
--
-- 1. plan_invitations.start_reminder：发送人决定对方接收后是否立即开启提醒。
--    默认 1 保持历史行为（老版本客户端不传该字段时仍是"接收即提醒"）。
ALTER TABLE plan_invitations
  ADD COLUMN start_reminder TINYINT(1) NOT NULL DEFAULT 1 AFTER delivery;

-- 2. 草稿保存：家人代录的草稿要记住收件档案与提醒选择，恢复时才能还原；
--    本人草稿的 profile_id 继续沿用原列。
ALTER TABLE plan_imports
  ADD COLUMN target_profile_id CHAR(36) NULL AFTER profile_id,
  ADD COLUMN start_reminder TINYINT(1) NULL AFTER purpose;
