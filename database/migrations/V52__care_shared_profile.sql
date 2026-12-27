ALTER TABLE medication_plans ADD COLUMN care_pending TINYINT NOT NULL DEFAULT 0;
ALTER TABLE care_requests ADD COLUMN start_reminder TINYINT NOT NULL DEFAULT 1;
ALTER TABLE plan_invitations ADD COLUMN closed_status VARCHAR(12) NULL;
