-- 仅修改新增行的默认值，已有账号的预警时间保持不变。
ALTER TABLE user_reminder_channels ALTER COLUMN missed_warning_minutes SET DEFAULT 90;
ALTER TABLE user_reminder_channels ALTER COLUMN auto_missed_minutes SET DEFAULT 120;
-- 一次性订阅只用于提醒，与用户登录身份分开。订阅换账号必须先取消。
ALTER TABLE user_reminder_channels ADD COLUMN subscription_id CHAR(36) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN subscribe_openid VARCHAR(64) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN subscribe_template VARCHAR(128) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN subscribe_credits INT NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX uk_subscribe_openid ON user_reminder_channels(subscribe_openid);

-- 预警按 alert_id 去重，到点按 task_id 去重。库存预警不挂靠虚构剂次。
ALTER TABLE reminder_deliveries MODIFY COLUMN task_id CHAR(36) NULL;
ALTER TABLE reminder_deliveries ADD COLUMN alert_id CHAR(36) NULL;
ALTER TABLE reminder_deliveries ADD COLUMN profile_id CHAR(36) NULL;
ALTER TABLE reminder_deliveries ADD COLUMN subscription_id CHAR(36) NULL;
CREATE UNIQUE INDEX uk_delivery_alert ON reminder_deliveries(user_id,alert_id,channel);
CREATE INDEX idx_delivery_pending ON reminder_deliveries(channel,status,created_at);
CREATE INDEX idx_dose_warning_time ON reminder_alerts(alert_type,dedupe_key,created_at);
