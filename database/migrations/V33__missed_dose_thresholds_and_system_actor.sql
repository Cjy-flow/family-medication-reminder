-- V33：漏服预警 / 自动标记阈值（用户级），并为系统自动记录提供专用 actor。
--
-- 背景：
--   * 原系统只有单一 60 分钟「漏服补提醒」，只发通知、不改任务状态。
--   * 本迁移为 user_reminder_channels（1:1 用户配置）增加两个阈值列，
--     使定时任务、日历、统计、延后窗口读取同一份用户级配置。
--   * medication_records.actor_id 是 NOT NULL + 外键 users(id)，自动标记漏服
--     不能用 NULL，也不能冒用真实用户（注销时会按 actor_id 删除记录）。
--     故插入一条 DISABLED 的系统账号，不可登录、不进通知收件人。

-- 1) 两个阈值列：复用现有渠道配置行，不新建表
ALTER TABLE user_reminder_channels
  ADD COLUMN missed_warning_minutes INTEGER NOT NULL DEFAULT 30 AFTER verification_attempts,
  ADD COLUMN auto_missed_minutes     INTEGER NOT NULL DEFAULT 60 AFTER missed_warning_minutes;

-- 2) 约束：5~1440 分钟，且自动标记必须晚于预警
ALTER TABLE user_reminder_channels
  ADD CONSTRAINT chk_urc_thresholds CHECK (
    missed_warning_minutes BETWEEN 5 AND 1440
    AND auto_missed_minutes BETWEEN 5 AND 1440
    AND auto_missed_minutes > missed_warning_minutes
  );

-- 3) 系统记录账号：固定 UUID + 用户名含 '.'/'-'（注册正则 ^[A-Za-z0-9_]{4,64}$ 无法占用）
--    WHERE NOT EXISTS 保证在本机库与全新库重放都幂等。
INSERT INTO users
  (id, username, password_hash, display_name, status, gender,
   must_change_password, session_version, is_test_account)
SELECT
  '00000000-0000-0000-0000-000000000001',
  'system.medication-bot', '!', '系统自动记录', 'DISABLED', 'UNSPECIFIED',
  FALSE, 0, TRUE
WHERE NOT EXISTS (
  SELECT 1 FROM users WHERE id = '00000000-0000-0000-0000-000000000001'
);
