-- V51: 旧计划保留原始汇总，不推测各盒分布。首次盘点时由用户确认拆分。
ALTER TABLE user_reminder_channels ADD COLUMN snooze_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE user_reminder_channels ADD COLUMN snooze_minutes INT NOT NULL DEFAULT 10;
ALTER TABLE user_reminder_channels ADD COLUMN snooze_count INT NOT NULL DEFAULT 1;
ALTER TABLE medication_plans ADD COLUMN stock_revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE medication_plans ADD COLUMN stock_threshold DECIMAL(10,2) NULL;
ALTER TABLE medication_plans ADD COLUMN threshold_unit VARCHAR(16) NULL;

CREATE TABLE plan_stock_boxes (
  id CHAR(36) PRIMARY KEY, plan_id CHAR(36) NOT NULL, medicine_id CHAR(36) NOT NULL,
  quantity DECIMAL(10,2) NOT NULL, unit VARCHAR(16) NOT NULL, expiry_date DATE NOT NULL,
  loose BOOLEAN NOT NULL DEFAULT FALSE, package_size DECIMAL(10,2) NULL,
  CHECK (quantity >= 0),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE
);
CREATE INDEX idx_plan_boxes ON plan_stock_boxes(plan_id,medicine_id,expiry_date);
CREATE TABLE plan_stock_allocations (
  record_id CHAR(36) NOT NULL, box_id CHAR(36) NOT NULL, amount DECIMAL(10,2) NOT NULL,
  PRIMARY KEY(record_id,box_id),
  FOREIGN KEY(record_id) REFERENCES medication_records(id) ON DELETE CASCADE,
  FOREIGN KEY(box_id) REFERENCES plan_stock_boxes(id) ON DELETE CASCADE
);
CREATE TABLE plan_stock_issues (
  plan_id CHAR(36) NOT NULL, kind VARCHAR(24) NOT NULL, episode CHAR(36) NOT NULL,
  title VARCHAR(120) NOT NULL, body VARCHAR(400) NOT NULL, first_short_date DATE NULL,
  amount DECIMAL(18,2) NOT NULL, unit VARCHAR(16) NOT NULL,
  PRIMARY KEY(plan_id,kind),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE
);
CREATE TABLE plan_stock_drafts (
  plan_id CHAR(36) NOT NULL, user_id CHAR(36) NOT NULL, revision BIGINT NOT NULL,
  payload MEDIUMTEXT NOT NULL, PRIMARY KEY(plan_id,user_id),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE,
  FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- 首次启用自动标记前，快照已超过时限的旧时点，不追溯写入历史漏服。
-- 同一任务重新排期后不再命中原时点，用户仍可手动记录或补录。
CREATE TABLE reminder_rule_exclusions (
  task_id CHAR(36) PRIMARY KEY, scheduled_at DATETIME NOT NULL,
  FOREIGN KEY(task_id) REFERENCES reminder_tasks(id) ON DELETE CASCADE
);
INSERT INTO reminder_rule_exclusions(task_id,scheduled_at)
SELECT t.id,t.scheduled_at FROM reminder_tasks t
JOIN medication_plans p ON p.id=t.plan_id
JOIN medication_profiles pr ON pr.id=p.profile_id
LEFT JOIN user_reminder_channels c ON c.user_id=pr.owner_user_id AND pr.profile_type='SELF'
LEFT JOIN reminder_tasks r1 ON r1.id=t.source_task_id
LEFT JOIN reminder_tasks r2 ON r2.id=r1.source_task_id
WHERE t.status='PENDING'
  AND TIMESTAMPDIFF(MINUTE,COALESCE(r2.scheduled_at,r1.scheduled_at,t.scheduled_at),CURRENT_TIMESTAMP)
      >= COALESCE(c.auto_missed_minutes,60);
