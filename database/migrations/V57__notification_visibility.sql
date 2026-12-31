-- 仅隐藏收件箱中的记录，保留业务关联、预警去重依据与原已读时间。
ALTER TABLE user_notifications
  ADD COLUMN deleted_at DATETIME NULL,
  ADD INDEX idx_notification_inbox (user_id, deleted_at, created_at, id);
