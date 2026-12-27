-- V35：漏服连续次数。由提醒侧逻辑按 (档案, 计划) 累加，
-- 达到阈值后通知家属，并把通知时间记在这里做去重。
-- 表结构必须与提醒侧读取方保持一致，不要擅自增删列。
CREATE TABLE missed_dose_streaks (
  profile_id CHAR(36) NOT NULL,
  plan_id CHAR(36) NOT NULL,
  streak_count INT NOT NULL DEFAULT 0,
  last_missed_at DATETIME NULL,
  family_notified_2x_at DATETIME NULL,
  PRIMARY KEY (profile_id, plan_id)
);
