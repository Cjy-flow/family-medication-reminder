-- Retain existing doctor codes and their identifiers; reuse the hand-off table with an explicit type.
ALTER TABLE doctor_plan_invitations
 ADD COLUMN code_type VARCHAR(24) NOT NULL DEFAULT 'DOCTOR',
 ADD COLUMN recipient_user_id CHAR(36) NULL,
 MODIFY COLUMN institution_id CHAR(36) NULL,
 MODIFY COLUMN institution_name VARCHAR(160) NULL,
 ADD CONSTRAINT ck_plan_code_type CHECK (code_type IN ('DOCTOR','FAMILY_OTC'));
UPDATE doctor_plan_invitations SET recipient_user_id=accepted_by WHERE accepted_by IS NOT NULL;
UPDATE doctor_plan_invitations c JOIN users u ON u.username=c.recipient_username
 SET c.recipient_user_id=u.id
 WHERE c.recipient_user_id IS NULL AND u.status='ACTIVE' AND u.closed_at IS NULL;
CREATE INDEX idx_plan_code_provider ON doctor_plan_invitations(doctor_user_id,created_at);
