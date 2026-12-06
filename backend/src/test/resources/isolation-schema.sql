CREATE TABLE IF NOT EXISTS medication_profiles (
 id VARCHAR(36) PRIMARY KEY, owner_user_id VARCHAR(36), created_by VARCHAR(36),
 primary_contact_user_id VARCHAR(36),
 profile_type VARCHAR(24), display_name VARCHAR(100), birth_date DATE,
 emergency_contact_name VARCHAR(100), emergency_contact_phone_masked VARCHAR(64),
 creation_reason VARCHAR(255), status VARCHAR(24), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS family_relations (
 id VARCHAR(36) PRIMARY KEY, profile_id VARCHAR(36), related_user_id VARCHAR(36),
 relation_type VARCHAR(24), status VARCHAR(24), confirmed_by VARCHAR(36),
 confirmed_at TIMESTAMP, ended_at TIMESTAMP
);
CREATE TABLE IF NOT EXISTS care_authorizations (
 id VARCHAR(36) PRIMARY KEY, family_relation_id VARCHAR(36), permission_code VARCHAR(40),
 granted_by VARCHAR(36), revoked_at TIMESTAMP, expires_at TIMESTAMP
);
CREATE TABLE IF NOT EXISTS ai_conversations (
 id VARCHAR(36) PRIMARY KEY, requester_id VARCHAR(36), profile_id VARCHAR(36), status VARCHAR(24),
 provider VARCHAR(32), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 title VARCHAR(60), pinned_at TIMESTAMP
);
CREATE TABLE IF NOT EXISTS ai_messages (
 id VARCHAR(36) PRIMARY KEY, conversation_id VARCHAR(36), role VARCHAR(24), content VARCHAR(4000),
 refusal_reason VARCHAR(255), image_id VARCHAR(36), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS ai_images (
 id VARCHAR(36) PRIMARY KEY, owner_id VARCHAR(36), image_data BLOB, image_mime VARCHAR(32),
 byte_size INT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS ai_sources (
 id VARCHAR(36) PRIMARY KEY, source_type VARCHAR(32), source_title VARCHAR(200),
 source_version VARCHAR(64), reviewer_name VARCHAR(100)
);
CREATE TABLE IF NOT EXISTS ai_citations (
 id VARCHAR(36) PRIMARY KEY, ai_message_id VARCHAR(36), source_id VARCHAR(36), excerpt VARCHAR(2000),
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS audit_logs (
 id VARCHAR(36) PRIMARY KEY, actor_id VARCHAR(36), actor_role VARCHAR(32), action VARCHAR(64),
 resource_type VARCHAR(64), resource_id VARCHAR(36), request_id VARCHAR(36), result VARCHAR(24),
 summary VARCHAR(4000), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 以下表只保留 AccountDeletionService 删除/置空时引用到的列。
-- H2 测试库只由 JPA 建 users / roles，其余业务表要在这里补齐，否则注销账号会撞"表不存在"。
CREATE TABLE IF NOT EXISTS medication_plans (
 id VARCHAR(36) PRIMARY KEY, created_by VARCHAR(36), profile_id VARCHAR(36),
 paused_at DATETIME NULL, reminder_enabled TINYINT DEFAULT 1
);
CREATE TABLE IF NOT EXISTS medication_records (
 id VARCHAR(36) PRIMARY KEY, actor_id VARCHAR(36), reminder_task_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS reminder_tasks (
 id VARCHAR(36) PRIMARY KEY, plan_id VARCHAR(36), source_task_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS security_alarms (
 id VARCHAR(36) PRIMARY KEY, target_profile_id VARCHAR(36), trigger_user_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS alarm_actions (
 id VARCHAR(36) PRIMARY KEY, alarm_id VARCHAR(36), operator_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS family_invitations (
 id VARCHAR(36) PRIMARY KEY, profile_id VARCHAR(36), inviter_id VARCHAR(36), invitee_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS refresh_tokens (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS login_logs (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS password_reset_requests (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36), handled_by VARCHAR(36), status VARCHAR(24)
);
CREATE TABLE IF NOT EXISTS user_notifications (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36), category VARCHAR(32), title VARCHAR(120),
 body VARCHAR(1000), link VARCHAR(200), read_at TIMESTAMP,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS medicines (
 id VARCHAR(36) PRIMARY KEY, created_by VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS medicine_categories (
 id VARCHAR(36) PRIMARY KEY, created_by VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS medicine_category_versions (
 id VARCHAR(36) PRIMARY KEY, created_by VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS medicine_leaflets (
 id VARCHAR(36) PRIMARY KEY, reviewed_by VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS special_medicine_catalog (
 id VARCHAR(36) PRIMARY KEY, maintained_by VARCHAR(36)
);

-- user_roles 由 JPA 建表（只有 user_id / role_code），生产库另有 granted_by 列。
-- 注销时要把"授权人"置空，这里补上；IF NOT EXISTS 保证每个测试方法重复执行不报错。
ALTER TABLE user_roles ADD COLUMN IF NOT EXISTS granted_by VARCHAR(36);

ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS medicine_id VARCHAR(36);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS source_type VARCHAR(24);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS prescription_version_id VARCHAR(36);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS special_request_id VARCHAR(36);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dosage_text VARCHAR(200);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS frequency_text VARCHAR(200);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS schedule_rule VARCHAR(2000);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS start_date DATE;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS end_date DATE;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS status VARCHAR(24);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS paused_at DATETIME NULL;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS reminder_enabled TINYINT DEFAULT 1;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dose_amount DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dose_unit VARCHAR(16);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS total_quantity DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS remaining_quantity DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS quantity_unit VARCHAR(16);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS expiry_date DATE;
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS generic_name VARCHAR(160);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS display_name VARCHAR(160);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS category_id VARCHAR(36);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS category_version INTEGER;
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS status VARCHAR(24);
ALTER TABLE medicine_categories ADD COLUMN IF NOT EXISTS code VARCHAR(64);
ALTER TABLE medicine_categories ADD COLUMN IF NOT EXISTS name VARCHAR(100);
ALTER TABLE medicine_categories ADD COLUMN IF NOT EXISTS category_type VARCHAR(32);
ALTER TABLE medicine_categories ADD COLUMN IF NOT EXISTS active_version INTEGER DEFAULT 1;
ALTER TABLE medicine_categories ADD COLUMN IF NOT EXISTS status VARCHAR(24);
ALTER TABLE reminder_tasks ADD COLUMN IF NOT EXISTS scheduled_at TIMESTAMP;
ALTER TABLE reminder_tasks ADD COLUMN IF NOT EXISTS status VARCHAR(24);
ALTER TABLE reminder_tasks ADD COLUMN IF NOT EXISTS postponed_until TIMESTAMP;
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS action VARCHAR(24);
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS medicine_name_snapshot VARCHAR(160);
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS actor_role VARCHAR(32);
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS note VARCHAR(500);
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS actual_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;
CREATE TABLE IF NOT EXISTS plan_imports (
 id CHAR(36) PRIMARY KEY,
 owner_id CHAR(36) NOT NULL,
 profile_id CHAR(36) NULL,
 purpose VARCHAR(24) NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 discarded_at DATETIME NULL,
 source_type VARCHAR(24) NOT NULL,
 original_text VARCHAR(40000) NOT NULL,
 image_data VARBINARY(6291456) NULL,
 image_mime VARCHAR(32) NULL,
 extracted_json VARCHAR(40000) NOT NULL,
 model_name VARCHAR(160) NULL,
 confirmed_result VARCHAR(40000) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);


CREATE TABLE IF NOT EXISTS plan_invitations (
 id CHAR(36) PRIMARY KEY,
 provider_user_id CHAR(36) NOT NULL,
 provider_name VARCHAR(100) NOT NULL,
 source_id CHAR(36) NOT NULL,
 invite_code VARCHAR(32) NOT NULL UNIQUE,
 recipient_username VARCHAR(64) NOT NULL,
 recipient_user_id CHAR(36) NULL,
 code_type VARCHAR(24) NOT NULL DEFAULT 'FAMILY_OTC',
 plans_json VARCHAR(40000) NOT NULL,
 expires_at DATETIME NOT NULL,
 accepted_by CHAR(36) NULL,
 accepted_profile_id CHAR(36) NULL,
 accepted_result VARCHAR(40000) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS plan_origins (
 plan_id CHAR(36) PRIMARY KEY,
 source_id CHAR(36) NOT NULL,
 invitation_id CHAR(36) NULL,
 provided_by CHAR(36) NOT NULL,
 provided_name VARCHAR(100) NOT NULL,
 institution_name VARCHAR(160) NULL,
 confirmed_by CHAR(36) NOT NULL,
 confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS user_reminder_channels (
 user_id CHAR(36) PRIMARY KEY,
 phone VARCHAR(255) NULL,
 phone_verified BOOLEAN NOT NULL DEFAULT FALSE,
 sms_enabled BOOLEAN NOT NULL DEFAULT FALSE,
 verification_hash CHAR(64) NULL,
 verification_until DATETIME NULL,
 verification_sent_at DATETIME NULL,
 verification_attempts INTEGER NOT NULL DEFAULT 0,
 missed_warning_minutes INTEGER NOT NULL DEFAULT 30,
 auto_missed_minutes INTEGER NOT NULL DEFAULT 60,
 CONSTRAINT chk_urc_thresholds CHECK (
   missed_warning_minutes BETWEEN 5 AND 1440
   AND auto_missed_minutes BETWEEN 5 AND 1440
   AND auto_missed_minutes > missed_warning_minutes
 )
);
CREATE TABLE IF NOT EXISTS reminder_deliveries (
 id CHAR(36) PRIMARY KEY,
 user_id CHAR(36) NOT NULL,
 task_id CHAR(36) NOT NULL,
 channel VARCHAR(24) NOT NULL,
 status VARCHAR(24) NOT NULL,
 attempts INTEGER NOT NULL DEFAULT 0,
 note VARCHAR(200) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT uk_reminder_delivery UNIQUE(user_id,task_id,channel)
);
CREATE TABLE IF NOT EXISTS phone_verification_events (
 id CHAR(36) PRIMARY KEY,
 user_id CHAR(36) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS medicine_name VARCHAR(160);
ALTER TABLE special_medicine_catalog ADD COLUMN IF NOT EXISTS medicine_id VARCHAR(36);
ALTER TABLE special_medicine_catalog ADD COLUMN IF NOT EXISTS status VARCHAR(24);
ALTER TABLE special_medicine_catalog ADD COLUMN IF NOT EXISTS effective_to TIMESTAMP;
ALTER TABLE plan_origins ADD COLUMN IF NOT EXISTS previous_plan_id VARCHAR(36);

-- ---------- V28：开题缺口补齐（与 database/migrations/V28 保持一致） ----------
-- 病史/过敏史：档案列表与问答授权的 SELECT 会读，缺列会让所有档案接口 500
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS medical_history VARCHAR(4000);
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS allergy_history VARCHAR(4000);
-- 条码：药品目录 SELECT 会读
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS barcode VARCHAR(64);
-- 剂量数值与库存：insertPlan / planInventories 会读写
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dose_amount DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dose_unit VARCHAR(16);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS total_quantity DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS remaining_quantity DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS quantity_unit VARCHAR(16);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS expiry_date DATE;
-- 手机号列已在上面的建表语句里改为 VARCHAR(255)：AES-256-GCM 的 Base64 远长于 24 字符。
-- H2 的 "ALTER COLUMN ... VARCHAR(n)" 语法与 MySQL 不同，直接建宽列更稳妥。

CREATE TABLE IF NOT EXISTS medicine_interactions (
 id VARCHAR(36) PRIMARY KEY,
 medicine_id VARCHAR(36),
 interacting_generic VARCHAR(160),
 risk_level VARCHAR(16),
 summary VARCHAR(500),
 advice VARCHAR(500),
 source_title VARCHAR(200),
 source_version VARCHAR(64),
 status VARCHAR(16) DEFAULT 'ACTIVE',
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS medicine_allergens (
 id VARCHAR(36) PRIMARY KEY,
 medicine_id VARCHAR(36),
 allergen_term VARCHAR(64),
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS reminder_alerts (
 id VARCHAR(36) PRIMARY KEY,
 user_id VARCHAR(36),
 alert_type VARCHAR(32),
 dedupe_key VARCHAR(160),
 title VARCHAR(120),
 body VARCHAR(400),
 channel VARCHAR(24),
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT uk_alert_dedupe UNIQUE (user_id, alert_type, dedupe_key)
);
