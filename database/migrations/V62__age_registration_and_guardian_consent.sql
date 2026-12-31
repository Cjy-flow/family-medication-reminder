-- 账号本人的年龄依据独立于任何用药档案。旧用户保留 NULL。
ALTER TABLE users ADD COLUMN account_birth VARCHAR(256) NULL;
ALTER TABLE users ADD COLUMN birth_basis VARCHAR(20) NULL;
ALTER TABLE users ADD COLUMN age_prompt VARCHAR(20) NULL;

CREATE TABLE registration_sessions (
 phone_hash VARCHAR(64) PRIMARY KEY,
 ticket_hash VARCHAR(64) NOT NULL UNIQUE,
 expires_at DATETIME NOT NULL,
 phone_cipher VARCHAR(256) NOT NULL,
 name_cipher VARCHAR(512) NULL,
 birth_cipher VARCHAR(256) NULL,
 identity_hash VARCHAR(64) NULL,
 basis VARCHAR(20) NULL
);
CREATE INDEX idx_registration_expiry ON registration_sessions(expires_at);

-- active_key 仅在有效流程中非空；终止后仍保留独立同意记录，不依赖通知或家庭授权。
CREATE TABLE guardian_consents (
 id VARCHAR(36) PRIMARY KEY,
 subject_hash VARCHAR(64) NOT NULL,
 active_key VARCHAR(64) UNIQUE,
 child_id VARCHAR(36) NULL,
 child_mask VARCHAR(32) NOT NULL,
 birth_cipher VARCHAR(256) NOT NULL,
 guardian_hash VARCHAR(64) NOT NULL,
 guardian_id VARCHAR(36) NULL,
 basis VARCHAR(20) NOT NULL,
 consent_scope VARCHAR(100) NOT NULL,
 state VARCHAR(20) NOT NULL,
 requested_at DATETIME NOT NULL,
 expires_at DATETIME NOT NULL,
 decided_at DATETIME NULL,
 activated_at DATETIME NULL,
 withdrawn_at DATETIME NULL,
 CHECK (state IN ('PENDING','APPROVED','REFUSED','WITHDRAWN','EXPIRED','ACTIVE'))
);
CREATE INDEX idx_guardian_queue ON guardian_consents(guardian_hash,state);
CREATE INDEX idx_child_consent ON guardian_consents(child_id,state);
