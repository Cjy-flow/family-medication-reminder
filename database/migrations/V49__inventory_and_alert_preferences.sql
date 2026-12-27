ALTER TABLE medication_plans ADD COLUMN package_size DECIMAL(10,2) NULL,
  ADD COLUMN package_count INT NULL;
ALTER TABLE user_reminder_channels
  ADD COLUMN dose_warning_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  ADD COLUMN care_alerts_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN expiry_warning_days INT NOT NULL DEFAULT 30,
  ADD COLUMN low_stock_threshold DECIMAL(10,2) NOT NULL DEFAULT 5;
ALTER TABLE medication_records
  ADD COLUMN stock_deducted DECIMAL(10,2) NULL,
  ADD COLUMN actual_quantity DECIMAL(10,2) NULL,
  ADD COLUMN actual_unit VARCHAR(16) NULL,
  ADD COLUMN voided_at DATETIME NULL;
CREATE TABLE low_stock_latches (
  user_id CHAR(36) NOT NULL,
  plan_id CHAR(36) NOT NULL,
  PRIMARY KEY(user_id, plan_id),
  FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY (plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE
);
