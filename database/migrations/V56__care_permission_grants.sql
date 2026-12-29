-- 照护权限细化与双向授权。
--
-- 旧表 care_authorizations 保留历史授权码与 CHECK 约束，不重建旧表：
-- 1. 照护人（related_user_id）的结构性权限按新码写入本表；
-- 2. 被照护人若需在照护管理期间自行修改某项，必须由照护人逐项把授权写入本表
--    （grantee_user_id = 档案本人，granted_by = 照护人），照护人不能给自己授权。
-- 每项权限独立一行，撤销写 revoked_at，不物理删除，保留授权追溯。
CREATE TABLE IF NOT EXISTS care_permission_grants (
  id CHAR(36) PRIMARY KEY,
  family_relation_id CHAR(36) NOT NULL,
  grantee_user_id CHAR(36) NOT NULL,
  permission_code VARCHAR(48) NOT NULL,
  granted_by CHAR(36) NOT NULL,
  granted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME NULL,
  revoked_at DATETIME NULL,
  CONSTRAINT fk_care_grant_relation FOREIGN KEY (family_relation_id) REFERENCES family_relations(id),
  CONSTRAINT fk_care_grant_grantee FOREIGN KEY (grantee_user_id) REFERENCES users(id),
  CONSTRAINT fk_care_grant_grantor FOREIGN KEY (granted_by) REFERENCES users(id),
  CONSTRAINT uk_care_permission_grant UNIQUE (family_relation_id, grantee_user_id, permission_code)
);
CREATE INDEX idx_care_grant_grantee ON care_permission_grants(grantee_user_id, permission_code);