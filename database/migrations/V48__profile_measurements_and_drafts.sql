ALTER TABLE medication_profiles
    DROP CHECK chk_mp_height_cm,
    MODIFY COLUMN height_cm DECIMAL(10,2) NULL,
    ADD COLUMN weight_kg DECIMAL(10,2) NULL,
    MODIFY COLUMN emergency_contact_phone_masked VARCHAR(255) NULL,
    ADD CONSTRAINT chk_mp_height_positive CHECK (height_cm IS NULL OR height_cm > 0),
    ADD CONSTRAINT chk_mp_weight_positive CHECK (weight_kg IS NULL OR weight_kg > 0);

CREATE TABLE medication_profile_drafts (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    form_cipher TEXT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_profile_draft_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX idx_profile_drafts_user ON medication_profile_drafts(user_id, updated_at);
