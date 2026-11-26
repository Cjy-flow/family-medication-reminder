-- Preserve historic reviews, but stop granting a separate review-doctor role.
INSERT IGNORE INTO user_roles (user_id, role_code)
SELECT ur.user_id, 'DOCTOR' FROM user_roles ur
JOIN doctor_profiles d ON d.user_id = ur.user_id AND d.status = 'APPROVED'
WHERE ur.role_code = 'REVIEW_DOCTOR';
DELETE FROM user_roles WHERE role_code = 'REVIEW_DOCTOR';
DELETE FROM roles WHERE code = 'REVIEW_DOCTOR';
UPDATE doctor_profiles SET applied_role = 'DOCTOR';
ALTER TABLE doctor_profiles ADD CONSTRAINT ck_only_doctor_application CHECK (applied_role = 'DOCTOR');
ALTER TABLE doctor_institution_bindings ADD COLUMN primary_doctor_id CHAR(36)
    GENERATED ALWAYS AS (CASE WHEN is_primary = TRUE THEN doctor_id ELSE NULL END) STORED,
    ADD UNIQUE KEY uk_doctor_primary_institution (primary_doctor_id);

ALTER TABLE medical_institutions ADD COLUMN institution_type VARCHAR(16) NOT NULL DEFAULT 'HOSPITAL';
UPDATE medical_institutions SET institution_type = 'CLINIC' WHERE name LIKE '%诊所%';

CREATE TABLE plan_imports (
 id CHAR(36) PRIMARY KEY,
 owner_id CHAR(36) NOT NULL,
 profile_id CHAR(36) NULL,
 purpose VARCHAR(24) NOT NULL,
 source_type VARCHAR(24) NOT NULL,
 original_text MEDIUMTEXT NOT NULL,
 image_data MEDIUMBLOB NULL,
 image_mime VARCHAR(32) NULL,
 extracted_json MEDIUMTEXT NOT NULL,
 model_name VARCHAR(160) NULL,
 confirmed_result MEDIUMTEXT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (owner_id) REFERENCES users(id),
 FOREIGN KEY (profile_id) REFERENCES medication_profiles(id)
) ENGINE=InnoDB;
CREATE INDEX idx_import_owner ON plan_imports(owner_id, created_at);

CREATE TABLE doctor_plan_invitations (
 id CHAR(36) PRIMARY KEY,
 doctor_user_id CHAR(36) NOT NULL,
 institution_id CHAR(36) NOT NULL,
 institution_name VARCHAR(160) NOT NULL,
 doctor_name VARCHAR(100) NOT NULL,
 source_id CHAR(36) NOT NULL,
 invite_code VARCHAR(32) NOT NULL UNIQUE,
 recipient_username VARCHAR(64) NOT NULL,
 plans_json MEDIUMTEXT NOT NULL,
 expires_at DATETIME NOT NULL,
 accepted_by CHAR(36) NULL,
 accepted_profile_id CHAR(36) NULL,
 accepted_result MEDIUMTEXT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (doctor_user_id) REFERENCES users(id),
 FOREIGN KEY (institution_id) REFERENCES medical_institutions(id),
 FOREIGN KEY (source_id) REFERENCES plan_imports(id)
) ENGINE=InnoDB;

CREATE TABLE plan_origins (
 plan_id CHAR(36) PRIMARY KEY,
 source_id CHAR(36) NOT NULL,
 invitation_id CHAR(36) NULL,
 provided_by CHAR(36) NOT NULL,
 provided_name VARCHAR(100) NOT NULL,
 institution_name VARCHAR(160) NULL,
 confirmed_by CHAR(36) NOT NULL,
 confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (plan_id) REFERENCES medication_plans(id),
 FOREIGN KEY (source_id) REFERENCES plan_imports(id)
) ENGINE=InnoDB;
