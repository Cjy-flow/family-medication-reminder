-- V32：医生功能彻底下线后的数据库收敛。
--
-- 背景：V27 已撤销 DOCTOR / REVIEW_DOCTOR 角色，V31 已删除三张历史审核表。
-- 本迁移完成剩余收敛：
--   1. 新建中立表 plan_invitations，承接原 doctor_plan_invitations 中的 FAMILY_OTC 家庭计划码；
--   2. 断开保留表 medication_plans 指向 prescription_versions 的外键；
--   3. 断开 prescriptions ⇄ prescription_versions 的循环引用；
--   4. 删除 6 张医生语义表；special_medicine_catalog 是药品属性/OTC 拦截依据，明确保留。
--
-- 兼容性：本机库已手工删除 doctor_plan_invitations，全新库则由 V1/V22/V24/V26 重建该表。
-- 因此所有旧表/外键操作都通过 information_schema 判断，保证两种状态下都能成功。

-- 1. 新建中立家庭计划码表。主键沿用项目统一的 CHAR(36) UUID。
CREATE TABLE IF NOT EXISTS plan_invitations (
  id                  CHAR(36) PRIMARY KEY,
  provider_user_id    CHAR(36) NOT NULL,
  provider_name       VARCHAR(100) NOT NULL,
  source_id           CHAR(36) NOT NULL,
  invite_code         VARCHAR(32) NOT NULL UNIQUE,
  recipient_username  VARCHAR(64) NOT NULL,
  recipient_user_id   CHAR(36) NULL,
  code_type           VARCHAR(24) NOT NULL DEFAULT 'FAMILY_OTC',
  plans_json          MEDIUMTEXT NOT NULL,
  expires_at          DATETIME NOT NULL,
  accepted_by         CHAR(36) NULL,
  accepted_profile_id CHAR(36) NULL,
  accepted_result     MEDIUMTEXT NULL,
  created_at          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT ck_plan_invitations_family_only CHECK (code_type = 'FAMILY_OTC'),
  CONSTRAINT fk_plan_invitation_provider FOREIGN KEY (provider_user_id) REFERENCES users(id),
  CONSTRAINT fk_plan_invitation_source FOREIGN KEY (source_id) REFERENCES plan_imports(id),
  KEY idx_plan_invitation_provider (provider_user_id, created_at),
  KEY idx_plan_invitation_recipient (recipient_user_id, code_type)
) ENGINE=InnoDB COMMENT='家庭用药计划码（中立，不含医生/机构语义）';

-- 2. 迁移历史 FAMILY_OTC 计划码。DOCTOR 历史码随医生功能下线不再保留。
SET @old_invitations_exists = (
  SELECT COUNT(*) FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'doctor_plan_invitations'
);
SET @sql := IF(@old_invitations_exists > 0,
  'INSERT INTO plan_invitations
     (id, provider_user_id, provider_name, source_id, invite_code,
      recipient_username, recipient_user_id, code_type, plans_json,
      expires_at, accepted_by, accepted_profile_id, accepted_result, created_at)
   SELECT id, doctor_user_id, doctor_name, source_id, invite_code,
          recipient_username, recipient_user_id, ''FAMILY_OTC'', plans_json,
          expires_at, accepted_by, accepted_profile_id, accepted_result, created_at
     FROM doctor_plan_invitations
    WHERE code_type = ''FAMILY_OTC''
   ON DUPLICATE KEY UPDATE id = VALUES(id)',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 删除旧计划码表后，才删除 medical_institutions（旧表有指向机构表的外键）。
SET @sql := IF(@old_invitations_exists > 0, 'DROP TABLE doctor_plan_invitations', 'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. 断开 medication_plans -> prescription_versions 外键。
UPDATE medication_plans SET prescription_version_id = NULL
 WHERE prescription_version_id IS NOT NULL;
SET @fk_plan_prescription_exists = (
  SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'medication_plans'
    AND CONSTRAINT_NAME = 'fk_plan_prescription_version'
    AND REFERENCED_TABLE_NAME = 'prescription_versions'
);
SET @sql := IF(@fk_plan_prescription_exists > 0,
  'ALTER TABLE medication_plans DROP FOREIGN KEY fk_plan_prescription_version',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 5. 断开 prescriptions ⇄ prescription_versions：先置空指针，再删除约束本身。
SET @prescriptions_exists = (
  SELECT COUNT(*) FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'prescriptions'
);
SET @sql := IF(@prescriptions_exists > 0,
  'UPDATE prescriptions SET current_version_id = NULL WHERE current_version_id IS NOT NULL',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @fk_current_version_exists = (
  SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'prescriptions'
    AND CONSTRAINT_NAME = 'fk_prescription_current_version'
);
SET @sql := IF(@fk_current_version_exists > 0,
  'ALTER TABLE prescriptions DROP FOREIGN KEY fk_prescription_current_version',
  'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 6. 删除 6 张医生语义表。顺序：审核/版本/处方/医患/医生/机构。
DROP TABLE IF EXISTS prescription_reviews;
DROP TABLE IF EXISTS prescription_versions;
DROP TABLE IF EXISTS prescriptions;
DROP TABLE IF EXISTS patient_doctor_relations;
DROP TABLE IF EXISTS doctor_profiles;
DROP TABLE IF EXISTS medical_institutions;

-- special_medicine_catalog 保留：它是药品目录的特殊管理标记，不属于医生功能。
