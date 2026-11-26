-- 修改或重置密码时递增版本，使该账号在所有设备上的旧 JWT 失效。
ALTER TABLE users ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;
