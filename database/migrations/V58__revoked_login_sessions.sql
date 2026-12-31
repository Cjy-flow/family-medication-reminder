CREATE TABLE revoked_login_sessions (
    token_digest VARCHAR(64) PRIMARY KEY,
    expires_at DATETIME NOT NULL,
    INDEX idx_revocation_expiry (expires_at)
);
