CREATE TABLE password_reset_grants (
    token_hash CHAR(64) NOT NULL PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    phone_hash VARCHAR(64) NOT NULL,
    session_version BIGINT NOT NULL,
    expires_at DATETIME NOT NULL,
    CONSTRAINT fk_password_reset_grant_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX idx_password_reset_grant_expiry ON password_reset_grants(expires_at);
