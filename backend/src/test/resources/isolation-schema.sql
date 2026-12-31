CREATE TABLE IF NOT EXISTS medication_profiles (
 id VARCHAR(36) PRIMARY KEY, owner_user_id VARCHAR(36), created_by VARCHAR(36),
 primary_contact_user_id VARCHAR(36),
 profile_type VARCHAR(24), display_name VARCHAR(100), birth_date DATE,
 emergency_contact_name VARCHAR(100), emergency_contact_phone_masked VARCHAR(255),
 creation_reason VARCHAR(255), status VARCHAR(24), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 source_profile_id VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS family_relations (
 id VARCHAR(36) PRIMARY KEY, profile_id VARCHAR(36), related_user_id VARCHAR(36),
 relation_type VARCHAR(24), status VARCHAR(24), confirmed_by VARCHAR(36),
 confirmed_at TIMESTAMP, ended_at TIMESTAMP
);
CREATE TABLE IF NOT EXISTS care_authorizations (
 id VARCHAR(36) PRIMARY KEY, family_relation_id VARCHAR(36), permission_code VARCHAR(40),
 granted_by VARCHAR(36), revoked_at TIMESTAMP, expires_at TIMESTAMP, granted_at TIMESTAMP
);
CREATE TABLE IF NOT EXISTS care_permission_grants (
 id VARCHAR(36) PRIMARY KEY, family_relation_id VARCHAR(36), grantee_user_id VARCHAR(36),
 permission_code VARCHAR(48), granted_by VARCHAR(36), granted_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 expires_at TIMESTAMP, revoked_at TIMESTAMP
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
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36), note VARCHAR(200), status VARCHAR(24),
 handled_by VARCHAR(36), handled_at TIMESTAMP, requested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS user_notifications (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36), category VARCHAR(32), title VARCHAR(120),
 body VARCHAR(1000), link VARCHAR(200), read_at TIMESTAMP, deleted_at TIMESTAMP,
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
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS dosage_text VARCHAR(500);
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
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS trade_name VARCHAR(160);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS dosage_form VARCHAR(64);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS manufacturer VARCHAR(160);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS approval_number VARCHAR(64);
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
-- 药品目录的 SELECT 会 LEFT JOIN 说明书取"最新已发布版本"；缺列会让 /api/v1/medicines 整页 500
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS ingredients VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS indications VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS dosage VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS contraindications VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS adverse_reactions VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS precautions VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS special_populations VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS interactions VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS medicine_id VARCHAR(36);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS title VARCHAR(200);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS version_label VARCHAR_IGNORECASE(64);
CREATE UNIQUE INDEX IF NOT EXISTS uk_leaflet_version ON medicine_leaflets(medicine_id,version_label);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS content VARCHAR(65535);
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS published_at TIMESTAMP;
ALTER TABLE medicine_leaflets ADD COLUMN IF NOT EXISTS status VARCHAR(24);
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
 missed_warning_minutes INTEGER NOT NULL DEFAULT 90,
 auto_missed_minutes INTEGER NOT NULL DEFAULT 120,
 CONSTRAINT chk_urc_thresholds CHECK (
   missed_warning_minutes BETWEEN 5 AND 1440
   AND auto_missed_minutes BETWEEN 5 AND 1440
   AND auto_missed_minutes > missed_warning_minutes
 )
);
CREATE TABLE IF NOT EXISTS reminder_deliveries (
 id CHAR(36) PRIMARY KEY,
 user_id CHAR(36) NOT NULL,
 task_id CHAR(36) NULL,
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
-- 药品目录 SELECT 会读 special_medicine_catalog.regulatory_basis 判断特殊管理标记
ALTER TABLE special_medicine_catalog ADD COLUMN IF NOT EXISTS regulatory_basis VARCHAR(500);
ALTER TABLE plan_origins ADD COLUMN IF NOT EXISTS previous_plan_id VARCHAR(36);

-- ---------- V28：开题缺口补齐（与 database/migrations/V28 保持一致） ----------
-- 病史/过敏史：档案列表与问答授权的 SELECT 会读，缺列会让所有档案接口 500
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS medical_history VARCHAR(4000);
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS allergy_history VARCHAR(4000);
-- ---------- V39：档案新增人口学字段（H2 不建 CHECK，与既有 schema 风格一致） ----------
-- 性别 / 身高 / 被照护家属关系：mapper 会读，缺列会让所有档案接口 500
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS gender VARCHAR(16);
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS height_cm DECIMAL(10,2);
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS weight_kg DECIMAL(10,2);
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS dependent_relation VARCHAR(32);
-- ---------- V40：档案姓名字段 ----------
-- mapper 会读，缺列会让所有档案接口 500
ALTER TABLE medication_profiles ADD COLUMN IF NOT EXISTS person_name VARCHAR(50);

-- ---------- V38：档案内药品资料 ----------
-- 接收家属附带档案时会复制这里的药品行，缺表会让审批直接 500
CREATE TABLE IF NOT EXISTS profile_medicines (
 id VARCHAR(36) PRIMARY KEY,
 profile_id VARCHAR(36) NOT NULL,
 medicine_id VARCHAR(36),
 display_name VARCHAR(160) NOT NULL,
 barcode VARCHAR(64),
 spec VARCHAR(120),
 batch_no VARCHAR(64),
 expiry_date DATE,
 status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
 created_by VARCHAR(36) NOT NULL,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- ---------- V41：照护申请 + 计划按授权关系直发 ----------
CREATE TABLE IF NOT EXISTS care_requests (
 id CHAR(36) PRIMARY KEY,
 requester_id CHAR(36) NOT NULL,
 target_user_id CHAR(36) NOT NULL,
 relation_type VARCHAR(32) NOT NULL,
 note VARCHAR(200) NULL,
 request_code VARCHAR(32) NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 profile_id CHAR(36) NULL,
 offered_profile_id CHAR(36) NULL,
 relation_id CHAR(36) NULL,
 expires_at DATETIME NOT NULL,
 responded_at DATETIME NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_care_request_code ON care_requests(request_code);
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS target_profile_id CHAR(36);
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS delivery VARCHAR(24) NOT NULL DEFAULT 'CODE';
-- 家属代录计划时发送人选择的提醒方式；历史数据按开启处理
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS start_reminder BOOLEAN NOT NULL DEFAULT TRUE;
-- 草稿保存核对后的家人档案与提醒选择
ALTER TABLE plan_imports ADD COLUMN IF NOT EXISTS target_profile_id CHAR(36);
ALTER TABLE plan_imports ADD COLUMN IF NOT EXISTS start_reminder BOOLEAN;
-- 授权写出 replaceAuthorizations 会写 granted_at；老测试库缺列会让审批直接 500
ALTER TABLE care_authorizations ADD COLUMN IF NOT EXISTS granted_at TIMESTAMP;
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

-- ---------- V34：管理后台目录字段 / 公告 / 问答复核（与 database/migrations/V34 一致） ----------
-- 药品目录给管理员维护的三个可选字段；barcode 已在上面的 V28 段补齐。
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS spec VARCHAR(120);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS batch_no VARCHAR(64);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS applicable_population VARCHAR(200);
ALTER TABLE medicines ADD COLUMN IF NOT EXISTS expiry_date DATE;

-- 分类版本留痕：管理员调整 active_version 时写入一条版本记录。
ALTER TABLE medicine_category_versions ADD COLUMN IF NOT EXISTS category_id VARCHAR(36);
ALTER TABLE medicine_category_versions ADD COLUMN IF NOT EXISTS version_number INTEGER;
ALTER TABLE medicine_category_versions ADD COLUMN IF NOT EXISTS basis VARCHAR(500);
ALTER TABLE medicine_category_versions ADD COLUMN IF NOT EXISTS effective_from TIMESTAMP;
ALTER TABLE medicine_category_versions ADD COLUMN IF NOT EXISTS effective_to TIMESTAMP;

-- 站点公告：H2 用 CLOB 对应 MySQL 的 TEXT，其余列与线上一致。
CREATE TABLE IF NOT EXISTS announcements (
 id VARCHAR(36) PRIMARY KEY,
 salutation VARCHAR(200),
 signature VARCHAR(200), sign_date VARCHAR(100),
 title VARCHAR(200) NOT NULL,
 content CLOB NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
 published_by VARCHAR(36),
 published_at DATETIME,
 created_at DATETIME NOT NULL,
 updated_at DATETIME NOT NULL
);

-- 问答复核：默认 PENDING，与线上 V34 保持一致。
ALTER TABLE ai_conversations ADD COLUMN IF NOT EXISTS review_status VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE ai_conversations ADD COLUMN IF NOT EXISTS reviewed_by VARCHAR(36);
ALTER TABLE ai_conversations ADD COLUMN IF NOT EXISTS reviewed_at DATETIME;
ALTER TABLE ai_conversations ADD COLUMN IF NOT EXISTS review_note VARCHAR(500);

-- ---------- V35：漏服连续次数（与 database/migrations/V35 完全一致） ----------
CREATE TABLE IF NOT EXISTS missed_dose_streaks (
 profile_id VARCHAR(36) NOT NULL,
 plan_id VARCHAR(36) NOT NULL,
 streak_count INT NOT NULL DEFAULT 0,
 last_missed_at DATETIME NULL,
 family_notified_2x_at DATETIME NULL,
 PRIMARY KEY (profile_id, plan_id)
);

CREATE TABLE IF NOT EXISTS medication_profile_drafts (
 id CHAR(36) PRIMARY KEY, user_id CHAR(36) NOT NULL, form_cipher TEXT NOT NULL,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS dose_warning_enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS care_alerts_enabled BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS expiry_warning_days INT NOT NULL DEFAULT 30;

ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS low_stock_threshold DECIMAL(10,2) NOT NULL DEFAULT 5;

ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS stock_deducted DECIMAL(10,2) NULL;

ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS actual_quantity DECIMAL(10,2) NULL;

ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS actual_unit VARCHAR(16) NULL;

ALTER TABLE medication_records ADD COLUMN IF NOT EXISTS voided_at DATETIME NULL;

CREATE TABLE IF NOT EXISTS low_stock_latches (user_id CHAR(36) NOT NULL, plan_id CHAR(36) NOT NULL, PRIMARY KEY(user_id,plan_id));

ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS package_size DECIMAL(10,2);
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS package_count INT;

ALTER TABLE care_requests ADD COLUMN IF NOT EXISTS plan_bundle TEXT;
ALTER TABLE care_requests ADD COLUMN IF NOT EXISTS plans_only TINYINT DEFAULT 0;

-- V51: 旧计划保留原始汇总，不推测各盒分布。首次盘点时由用户确认拆分。
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS snooze_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS snooze_minutes INT NOT NULL DEFAULT 10;
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS snooze_count INT NOT NULL DEFAULT 1;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS stock_revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS stock_threshold DECIMAL(10,2) NULL;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS threshold_unit VARCHAR(16) NULL;

CREATE TABLE IF NOT EXISTS plan_stock_boxes (
  id VARCHAR(36) PRIMARY KEY, plan_id VARCHAR(36) NOT NULL, medicine_id VARCHAR(36) NOT NULL,
  quantity DECIMAL(10,2) NOT NULL, unit VARCHAR(16) NOT NULL, expiry_date DATE NOT NULL,
  loose BOOLEAN NOT NULL DEFAULT FALSE, package_size DECIMAL(10,2) NULL,
  CHECK (quantity >= 0),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_plan_boxes ON plan_stock_boxes(plan_id,medicine_id,expiry_date);
CREATE TABLE IF NOT EXISTS plan_stock_allocations (
  record_id VARCHAR(36) NOT NULL, box_id VARCHAR(36) NOT NULL, amount DECIMAL(10,2) NOT NULL,
  PRIMARY KEY(record_id,box_id),
  FOREIGN KEY(record_id) REFERENCES medication_records(id) ON DELETE CASCADE,
  FOREIGN KEY(box_id) REFERENCES plan_stock_boxes(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS plan_stock_issues (
  plan_id VARCHAR(36) NOT NULL, kind VARCHAR(24) NOT NULL, episode VARCHAR(36) NOT NULL,
  title VARCHAR(120) NOT NULL, body VARCHAR(400) NOT NULL, first_short_date DATE NULL,
  amount DECIMAL(18,2) NOT NULL, unit VARCHAR(16) NOT NULL,
  PRIMARY KEY(plan_id,kind),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS plan_stock_drafts (
  plan_id VARCHAR(36) NOT NULL, user_id VARCHAR(36) NOT NULL, revision BIGINT NOT NULL,
  payload CLOB NOT NULL, PRIMARY KEY(plan_id,user_id),
  FOREIGN KEY(plan_id) REFERENCES medication_plans(id) ON DELETE CASCADE,
  FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- 首次启用自动标记前，快照已超过时限的旧时点，不追溯写入历史漏服。
-- 同一任务重新排期后不再命中原时点，用户仍可手动记录或补录。
CREATE TABLE IF NOT EXISTS reminder_rule_exclusions (
  task_id VARCHAR(36) PRIMARY KEY, scheduled_at DATETIME NOT NULL,
  FOREIGN KEY(task_id) REFERENCES reminder_tasks(id) ON DELETE CASCADE
);

ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS care_pending TINYINT NOT NULL DEFAULT 0;
ALTER TABLE care_requests ADD COLUMN IF NOT EXISTS start_reminder TINYINT NOT NULL DEFAULT 1;
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS closed_status VARCHAR(12) NULL;

-- 原计划保留历史。已接收的旧邀请通过 plan_origins 识别发送人，无需回填。
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS shared_by CHAR(36) NULL;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS plan_revision INT NOT NULL DEFAULT 0;
ALTER TABLE medication_plans ADD COLUMN IF NOT EXISTS withdrawn_at DATETIME NULL;
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS base_plan_id CHAR(36) NULL;
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS base_revision INT NULL;
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS change_kind VARCHAR(12) NULL;
ALTER TABLE plan_invitations ADD COLUMN IF NOT EXISTS before_json TEXT NULL;
CREATE INDEX IF NOT EXISTS idx_invitation_base ON plan_invitations(base_plan_id,accepted_by,closed_status);

ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS subscription_id CHAR(36) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS subscribe_openid VARCHAR(64) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS subscribe_template VARCHAR(128) NULL;
ALTER TABLE user_reminder_channels ADD COLUMN IF NOT EXISTS subscribe_credits INT NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_subscribe_openid ON user_reminder_channels(subscribe_openid);
ALTER TABLE reminder_deliveries ADD COLUMN IF NOT EXISTS alert_id CHAR(36) NULL;
ALTER TABLE reminder_deliveries ADD COLUMN IF NOT EXISTS profile_id CHAR(36) NULL;
ALTER TABLE reminder_deliveries ADD COLUMN IF NOT EXISTS subscription_id CHAR(36) NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_delivery_alert ON reminder_deliveries(user_id,alert_id,channel);
CREATE INDEX IF NOT EXISTS idx_delivery_pending ON reminder_deliveries(channel,status,created_at);
CREATE INDEX IF NOT EXISTS idx_dose_warning_time ON reminder_alerts(alert_type,dedupe_key,created_at);

CREATE TABLE IF NOT EXISTS revoked_login_sessions (token_digest VARCHAR(64) PRIMARY KEY,expires_at TIMESTAMP NOT NULL);
ALTER TABLE profile_medicines ADD COLUMN IF NOT EXISTS intended_population VARCHAR(160) NULL;
ALTER TABLE profile_medicines ADD COLUMN IF NOT EXISTS usage_note VARCHAR(240) NULL;

CREATE TABLE IF NOT EXISTS registration_sessions (
 phone_hash VARCHAR(64) PRIMARY KEY,
 ticket_hash VARCHAR(64) NOT NULL UNIQUE,
 expires_at DATETIME NOT NULL,
 phone_cipher VARCHAR(256) NOT NULL,
 name_cipher VARCHAR(512) NULL,
 birth_cipher VARCHAR(256) NULL,
 identity_hash VARCHAR(64) NULL,
 basis VARCHAR(20) NULL
);
CREATE INDEX IF NOT EXISTS idx_registration_expiry ON registration_sessions(expires_at);

-- active_key 仅在有效流程中非空；终止后仍保留独立同意记录，不依赖通知或家庭授权。
CREATE TABLE IF NOT EXISTS guardian_consents (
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
CREATE INDEX IF NOT EXISTS idx_guardian_queue ON guardian_consents(guardian_hash,state);
CREATE INDEX IF NOT EXISTS idx_child_consent ON guardian_consents(child_id,state);
