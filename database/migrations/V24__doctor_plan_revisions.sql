ALTER TABLE doctor_plan_invitations ADD COLUMN replaces_plan_id CHAR(36) NULL;
ALTER TABLE plan_origins ADD COLUMN previous_plan_id CHAR(36) NULL;
ALTER TABLE medical_institutions ADD CONSTRAINT ck_medical_institution_type CHECK (institution_type IN ('HOSPITAL','CLINIC'));
CREATE INDEX idx_phone_verification_user_time ON phone_verification_events(user_id,created_at);
