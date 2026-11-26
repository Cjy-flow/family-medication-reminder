-- 家庭用药提醒系统：MySQL 8 初始数据库结构
-- 仅用于校内教学原型，严禁写入真实患者、病历或证件数据。

CREATE DATABASE IF NOT EXISTS medremind
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE medremind;

-- 账号、角色、机构和医生资质
CREATE TABLE users (
  id CHAR(36) PRIMARY KEY,
  username VARCHAR(64) NOT NULL UNIQUE,
  password_hash VARCHAR(100) NOT NULL,
  display_name VARCHAR(100) NOT NULL,
  phone_masked VARCHAR(32) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DISABLED'))
) ENGINE=InnoDB COMMENT='平台账号，不保存真实身份证信息';

CREATE TABLE roles (
  code VARCHAR(32) PRIMARY KEY,
  name VARCHAR(64) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE user_roles (
  user_id CHAR(36) NOT NULL,
  role_code VARCHAR(32) NOT NULL,
  granted_by CHAR(36) NULL,
  granted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (user_id, role_code),
  CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES users(id),
  CONSTRAINT fk_user_roles_role FOREIGN KEY (role_code) REFERENCES roles(code),
  CONSTRAINT fk_user_roles_granter FOREIGN KEY (granted_by) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE medical_institutions (
  id CHAR(36) PRIMARY KEY,
  name VARCHAR(160) NOT NULL,
  institution_code VARCHAR(64) NOT NULL UNIQUE,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_institution_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB;

CREATE TABLE doctor_profiles (
  id CHAR(36) PRIMARY KEY,
  user_id CHAR(36) NOT NULL UNIQUE,
  real_name VARCHAR(100) NOT NULL,
  department VARCHAR(100) NOT NULL,
  title VARCHAR(100) NOT NULL,
  credential_number_masked VARCHAR(64) NOT NULL,
  proof_file_key VARCHAR(255) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'NOT_SUBMITTED',
  valid_from DATE NULL,
  valid_to DATE NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_doctor_profile_user FOREIGN KEY (user_id) REFERENCES users(id),
  CHECK (status IN ('NOT_SUBMITTED', 'PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED', 'LEFT'))
) ENGINE=InnoDB COMMENT='医生资料和资格状态';

CREATE TABLE doctor_institution_bindings (
  id CHAR(36) PRIMARY KEY,
  doctor_id CHAR(36) NOT NULL,
  institution_id CHAR(36) NOT NULL,
  is_primary BOOLEAN NOT NULL DEFAULT TRUE,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  valid_from DATE NULL,
  valid_to DATE NULL,
  reviewed_by CHAR(36) NULL,
  reviewed_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_doctor_binding_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profiles(id),
  CONSTRAINT fk_doctor_binding_institution FOREIGN KEY (institution_id) REFERENCES medical_institutions(id),
  CONSTRAINT fk_doctor_binding_reviewer FOREIGN KEY (reviewed_by) REFERENCES users(id),
  UNIQUE KEY uk_doctor_institution (doctor_id, institution_id),
  CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED', 'ENDED'))
) ENGINE=InnoDB;

CREATE TABLE doctor_credential_reviews (
  id CHAR(36) PRIMARY KEY,
  doctor_id CHAR(36) NOT NULL,
  reviewer_id CHAR(36) NOT NULL,
  action VARCHAR(24) NOT NULL,
  comment VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_credential_review_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profiles(id),
  CONSTRAINT fk_credential_review_reviewer FOREIGN KEY (reviewer_id) REFERENCES users(id),
  CHECK (action IN ('SUBMITTED', 'APPROVED', 'REJECTED', 'SUSPENDED', 'LEFT'))
) ENGINE=InnoDB;

-- 用药档案、家庭关系、照护授权和医患关系
CREATE TABLE medication_profiles (
  id CHAR(36) PRIMARY KEY,
  owner_user_id CHAR(36) NULL,
  profile_type VARCHAR(24) NOT NULL,
  display_name VARCHAR(100) NOT NULL,
  birth_date DATE NULL,
  primary_contact_user_id CHAR(36) NULL,
  emergency_contact_name VARCHAR(100) NULL,
  emergency_contact_phone_masked VARCHAR(32) NULL,
  created_by CHAR(36) NOT NULL,
  creation_reason VARCHAR(300) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_profile_owner FOREIGN KEY (owner_user_id) REFERENCES users(id),
  CONSTRAINT fk_profile_contact FOREIGN KEY (primary_contact_user_id) REFERENCES users(id),
  CONSTRAINT fk_profile_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (profile_type IN ('SELF', 'DEPENDENT', 'MIXED')),
  CHECK (status IN ('ACTIVE', 'ARCHIVED'))
) ENGINE=InnoDB;

CREATE TABLE family_invitations (
  id CHAR(36) PRIMARY KEY,
  inviter_id CHAR(36) NOT NULL,
  invitee_id CHAR(36) NOT NULL,
  profile_id CHAR(36) NOT NULL,
  proposed_relation VARCHAR(32) NOT NULL,
  invitation_code VARCHAR(64) NOT NULL UNIQUE,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  expires_at DATETIME NOT NULL,
  accepted_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_family_inviter FOREIGN KEY (inviter_id) REFERENCES users(id),
  CONSTRAINT fk_family_invitee FOREIGN KEY (invitee_id) REFERENCES users(id),
  CONSTRAINT fk_family_invitation_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'REVOKED'))
) ENGINE=InnoDB;

CREATE TABLE family_relations (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  related_user_id CHAR(36) NOT NULL,
  relation_type VARCHAR(32) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  confirmed_by CHAR(36) NOT NULL,
  confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  ended_at DATETIME NULL,
  CONSTRAINT fk_family_relation_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_family_relation_user FOREIGN KEY (related_user_id) REFERENCES users(id),
  CONSTRAINT fk_family_relation_confirmer FOREIGN KEY (confirmed_by) REFERENCES users(id),
  UNIQUE KEY uk_profile_related_user (profile_id, related_user_id),
  CHECK (relation_type IN ('SELF', 'PARENT', 'CHILD', 'SPOUSE', 'RELATIVE', 'CAREGIVER')),
  CHECK (status IN ('ACTIVE', 'REVOKED', 'ENDED'))
) ENGINE=InnoDB;

CREATE TABLE care_authorizations (
  id CHAR(36) PRIMARY KEY,
  family_relation_id CHAR(36) NOT NULL,
  permission_code VARCHAR(48) NOT NULL,
  granted_by CHAR(36) NOT NULL,
  granted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME NULL,
  revoked_at DATETIME NULL,
  CONSTRAINT fk_care_auth_relation FOREIGN KEY (family_relation_id) REFERENCES family_relations(id),
  CONSTRAINT fk_care_auth_granter FOREIGN KEY (granted_by) REFERENCES users(id),
  UNIQUE KEY uk_relation_permission (family_relation_id, permission_code),
  CHECK (permission_code IN ('VIEW_PROFILE', 'VIEW_REMINDERS', 'ADD_OTC_REMINDER', 'EDIT_OWN_REMINDER', 'DELETE_OWN_REMINDER', 'CONFIRM_MEDICATION', 'VIEW_MEDICATION_RECORDS', 'MANAGE_EMERGENCY_CONTACT'))
) ENGINE=InnoDB;

CREATE TABLE patient_doctor_relations (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  doctor_id CHAR(36) NOT NULL,
  applicant_id CHAR(36) NOT NULL,
  confirmer_id CHAR(36) NULL,
  relation_type VARCHAR(24) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  confirmed_at DATETIME NULL,
  start_at DATETIME NULL,
  end_at DATETIME NULL,
  CONSTRAINT fk_patient_doctor_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_patient_doctor_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profiles(id),
  CONSTRAINT fk_patient_doctor_applicant FOREIGN KEY (applicant_id) REFERENCES users(id),
  CONSTRAINT fk_patient_doctor_confirmer FOREIGN KEY (confirmer_id) REFERENCES users(id),
  UNIQUE KEY uk_profile_doctor (profile_id, doctor_id),
  CHECK (relation_type IN ('PATIENT_REQUEST', 'AUTH_CODE', 'ADMIN_MANAGED')),
  CHECK (status IN ('PENDING', 'ACTIVE', 'REJECTED', 'EXPIRED', 'ENDED'))
) ENGINE=InnoDB;

-- 药品目录、说明书和特殊药品配置
CREATE TABLE medicine_categories (
  id CHAR(36) PRIMARY KEY,
  code VARCHAR(64) NOT NULL UNIQUE,
  name VARCHAR(100) NOT NULL,
  category_type VARCHAR(32) NOT NULL,
  active_version INTEGER NOT NULL DEFAULT 1,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_category_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (category_type IN ('OTC', 'PRESCRIPTION', 'SPECIAL', 'CONTROLLED')),
  CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB;

CREATE TABLE medicine_category_versions (
  id CHAR(36) PRIMARY KEY,
  category_id CHAR(36) NOT NULL,
  version_number INTEGER NOT NULL,
  basis VARCHAR(500) NOT NULL,
  effective_from DATETIME NOT NULL,
  effective_to DATETIME NULL,
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_category_version_category FOREIGN KEY (category_id) REFERENCES medicine_categories(id),
  CONSTRAINT fk_category_version_creator FOREIGN KEY (created_by) REFERENCES users(id),
  UNIQUE KEY uk_category_version (category_id, version_number)
) ENGINE=InnoDB;

CREATE TABLE medicines (
  id CHAR(36) PRIMARY KEY,
  generic_name VARCHAR(160) NOT NULL,
  display_name VARCHAR(160) NOT NULL,
  category_id CHAR(36) NOT NULL,
  category_version INTEGER NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PUBLISHED',
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_medicine_category FOREIGN KEY (category_id) REFERENCES medicine_categories(id),
  CONSTRAINT fk_medicine_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED'))
) ENGINE=InnoDB;

CREATE TABLE medicine_leaflets (
  id CHAR(36) PRIMARY KEY,
  medicine_id CHAR(36) NOT NULL,
  title VARCHAR(200) NOT NULL,
  content TEXT NOT NULL,
  version_label VARCHAR(64) NOT NULL,
  reviewed_by CHAR(36) NOT NULL,
  published_at DATETIME NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PUBLISHED',
  CONSTRAINT fk_leaflet_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT fk_leaflet_reviewer FOREIGN KEY (reviewed_by) REFERENCES users(id),
  UNIQUE KEY uk_leaflet_version (medicine_id, version_label),
  CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED'))
) ENGINE=InnoDB;

CREATE TABLE special_medicine_catalog (
  id CHAR(36) PRIMARY KEY,
  medicine_id CHAR(36) NOT NULL UNIQUE,
  regulatory_basis VARCHAR(500) NOT NULL,
  effective_from DATETIME NOT NULL,
  effective_to DATETIME NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  maintained_by CHAR(36) NOT NULL,
  CONSTRAINT fk_special_catalog_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT fk_special_catalog_maintainer FOREIGN KEY (maintained_by) REFERENCES users(id),
  CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB;

-- 医嘱、版本、审核和监护人证明
CREATE TABLE prescriptions (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  doctor_id CHAR(36) NOT NULL,
  institution_id CHAR(36) NOT NULL,
  current_version_id CHAR(36) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'DRAFT',
  effective_from DATETIME NULL,
  effective_to DATETIME NULL,
  stopped_at DATETIME NULL,
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  version BIGINT NOT NULL DEFAULT 0,
  CONSTRAINT fk_prescription_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_prescription_doctor FOREIGN KEY (doctor_id) REFERENCES doctor_profiles(id),
  CONSTRAINT fk_prescription_institution FOREIGN KEY (institution_id) REFERENCES medical_institutions(id),
  CONSTRAINT fk_prescription_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (status IN ('DRAFT', 'PENDING_REVIEW', 'APPROVED', 'REJECTED', 'PENDING_EFFECTIVE', 'ACTIVE', 'PENDING_STOP', 'STOPPED', 'EXPIRED'))
) ENGINE=InnoDB;

CREATE TABLE prescription_versions (
  id CHAR(36) PRIMARY KEY,
  prescription_id CHAR(36) NOT NULL,
  version_number INTEGER NOT NULL,
  medicine_id CHAR(36) NOT NULL,
  dosage_text VARCHAR(200) NOT NULL,
  frequency_text VARCHAR(200) NOT NULL,
  schedule_rule JSON NOT NULL,
  duration_days INTEGER NULL,
  notes VARCHAR(1000) NULL,
  created_by CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_prescription_version_prescription FOREIGN KEY (prescription_id) REFERENCES prescriptions(id),
  CONSTRAINT fk_prescription_version_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT fk_prescription_version_creator FOREIGN KEY (created_by) REFERENCES users(id),
  UNIQUE KEY uk_prescription_version (prescription_id, version_number)
) ENGINE=InnoDB COMMENT='已审核版本永不覆盖';

ALTER TABLE prescriptions
  ADD CONSTRAINT fk_prescription_current_version
  FOREIGN KEY (current_version_id) REFERENCES prescription_versions(id);

CREATE TABLE prescription_reviews (
  id CHAR(36) PRIMARY KEY,
  prescription_version_id CHAR(36) NOT NULL,
  reviewer_doctor_id CHAR(36) NOT NULL,
  decision VARCHAR(24) NOT NULL,
  opinion VARCHAR(1000) NULL,
  reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_prescription_review_version FOREIGN KEY (prescription_version_id) REFERENCES prescription_versions(id),
  CONSTRAINT fk_prescription_review_doctor FOREIGN KEY (reviewer_doctor_id) REFERENCES doctor_profiles(id),
  UNIQUE KEY uk_version_reviewer (prescription_version_id, reviewer_doctor_id),
  CHECK (decision IN ('APPROVED', 'REJECTED'))
) ENGINE=InnoDB COMMENT='服务层必须校验审核人与创建医生不同';

CREATE TABLE special_medicine_requests (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  applicant_id CHAR(36) NOT NULL,
  prescription_id CHAR(36) NOT NULL,
  proof_file_key VARCHAR(255) NULL,
  proof_file_hash CHAR(64) NULL,
  stated_institution_name VARCHAR(160) NOT NULL,
  stated_doctor_name VARCHAR(100) NOT NULL,
  stated_effective_to DATETIME NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  reviewer_id CHAR(36) NULL,
  review_comment VARCHAR(1000) NULL,
  reviewed_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_special_request_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_special_request_applicant FOREIGN KEY (applicant_id) REFERENCES users(id),
  CONSTRAINT fk_special_request_prescription FOREIGN KEY (prescription_id) REFERENCES prescriptions(id),
  CONSTRAINT fk_special_request_reviewer FOREIGN KEY (reviewer_id) REFERENCES users(id),
  CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))
) ENGINE=InnoDB;

-- 用药计划、提醒任务和不可变服药记录
CREATE TABLE medication_plans (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  medicine_id CHAR(36) NOT NULL,
  source_type VARCHAR(24) NOT NULL,
  prescription_version_id CHAR(36) NULL,
  special_request_id CHAR(36) NULL,
  created_by CHAR(36) NOT NULL,
  dosage_text VARCHAR(200) NULL,
  frequency_text VARCHAR(200) NULL,
  schedule_rule JSON NOT NULL,
  start_date DATE NOT NULL,
  end_date DATE NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_plan_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_plan_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT fk_plan_prescription_version FOREIGN KEY (prescription_version_id) REFERENCES prescription_versions(id),
  CONSTRAINT fk_plan_special_request FOREIGN KEY (special_request_id) REFERENCES special_medicine_requests(id),
  CONSTRAINT fk_plan_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CHECK (source_type IN ('DOCTOR_PRESCRIPTION', 'GUARDIAN_OTC', 'SELF_OTC', 'SPECIAL_PROOF')),
  CHECK (status IN ('ACTIVE', 'STOPPED', 'EXPIRED'))
) ENGINE=InnoDB COMMENT='服务层限制处方/特殊药品提醒的剂量字段来源';

CREATE TABLE reminder_tasks (
  id CHAR(36) PRIMARY KEY,
  plan_id CHAR(36) NOT NULL,
  scheduled_at DATETIME NOT NULL,
  source_task_id CHAR(36) NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  postponed_until DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_task_plan FOREIGN KEY (plan_id) REFERENCES medication_plans(id),
  CONSTRAINT fk_task_source FOREIGN KEY (source_task_id) REFERENCES reminder_tasks(id),
  UNIQUE KEY uk_plan_schedule (plan_id, scheduled_at),
  CHECK (status IN ('PENDING', 'COMPLETED', 'MISSED', 'SKIPPED', 'POSTPONED', 'CANCELLED'))
) ENGINE=InnoDB;

CREATE TABLE medication_records (
  id CHAR(36) PRIMARY KEY,
  reminder_task_id CHAR(36) NOT NULL,
  action VARCHAR(24) NOT NULL,
  actor_id CHAR(36) NOT NULL,
  actor_role VARCHAR(32) NOT NULL,
  actual_at DATETIME NOT NULL,
  note VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_medication_record_task FOREIGN KEY (reminder_task_id) REFERENCES reminder_tasks(id),
  CONSTRAINT fk_medication_record_actor FOREIGN KEY (actor_id) REFERENCES users(id),
  CHECK (action IN ('TAKEN', 'MISSED', 'SKIPPED', 'POSTPONED', 'PARTIAL'))
) ENGINE=InnoDB COMMENT='追加式事实记录，禁止 UPDATE/DELETE';

-- 告警、审计、登录会话和受控 AI 问答
CREATE TABLE security_alarms (
  id CHAR(36) PRIMARY KEY,
  alarm_type VARCHAR(64) NOT NULL,
  risk_level VARCHAR(16) NOT NULL,
  trigger_user_id CHAR(36) NULL,
  target_profile_id CHAR(36) NULL,
  target_medicine_id CHAR(36) NULL,
  request_summary JSON NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  restriction_active BOOLEAN NOT NULL DEFAULT FALSE,
  triggered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_alarm_user FOREIGN KEY (trigger_user_id) REFERENCES users(id),
  CONSTRAINT fk_alarm_profile FOREIGN KEY (target_profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_alarm_medicine FOREIGN KEY (target_medicine_id) REFERENCES medicines(id),
  CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
  CHECK (status IN ('PENDING', 'PROCESSING', 'CLOSED', 'FALSE_POSITIVE', 'ESCALATED'))
) ENGINE=InnoDB;

CREATE TABLE alarm_actions (
  id CHAR(36) PRIMARY KEY,
  alarm_id CHAR(36) NOT NULL,
  operator_id CHAR(36) NOT NULL,
  action VARCHAR(32) NOT NULL,
  result_note VARCHAR(1000) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_alarm_action_alarm FOREIGN KEY (alarm_id) REFERENCES security_alarms(id),
  CONSTRAINT fk_alarm_action_operator FOREIGN KEY (operator_id) REFERENCES users(id),
  CHECK (action IN ('START_PROCESSING', 'CLOSE', 'MARK_FALSE_POSITIVE', 'ESCALATE', 'KEEP_RESTRICTED', 'LIFT_RESTRICTION'))
) ENGINE=InnoDB;

CREATE TABLE audit_logs (
  id CHAR(36) PRIMARY KEY,
  actor_id CHAR(36) NULL,
  actor_role VARCHAR(32) NULL,
  action VARCHAR(100) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  resource_id CHAR(36) NULL,
  request_id VARCHAR(64) NULL,
  result VARCHAR(24) NOT NULL,
  summary JSON NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_audit_actor FOREIGN KEY (actor_id) REFERENCES users(id),
  CHECK (result IN ('SUCCESS', 'DENIED', 'FAILED'))
) ENGINE=InnoDB;

CREATE TABLE login_logs (
  id CHAR(36) PRIMARY KEY,
  user_id CHAR(36) NULL,
  login_name VARCHAR(64) NOT NULL,
  result VARCHAR(24) NOT NULL,
  ip_hash CHAR(64) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_login_log_user FOREIGN KEY (user_id) REFERENCES users(id),
  CHECK (result IN ('SUCCESS', 'FAILED', 'LOGOUT'))
) ENGINE=InnoDB;

CREATE TABLE refresh_tokens (
  id CHAR(36) PRIMARY KEY,
  user_id CHAR(36) NOT NULL,
  token_hash CHAR(64) NOT NULL UNIQUE,
  expires_at DATETIME NOT NULL,
  revoked_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_refresh_token_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE ai_conversations (
  id CHAR(36) PRIMARY KEY,
  profile_id CHAR(36) NOT NULL,
  requester_id CHAR(36) NOT NULL,
  provider VARCHAR(32) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_ai_conversation_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_ai_conversation_requester FOREIGN KEY (requester_id) REFERENCES users(id),
  CHECK (provider IN ('EXTERNAL_API', 'OLLAMA')),
  CHECK (status IN ('ACTIVE', 'CLOSED'))
) ENGINE=InnoDB;

CREATE TABLE ai_messages (
  id CHAR(36) PRIMARY KEY,
  conversation_id CHAR(36) NOT NULL,
  role VARCHAR(16) NOT NULL,
  content TEXT NOT NULL,
  refusal_reason VARCHAR(64) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_ai_message_conversation FOREIGN KEY (conversation_id) REFERENCES ai_conversations(id),
  CHECK (role IN ('USER', 'ASSISTANT', 'SYSTEM'))
) ENGINE=InnoDB;

CREATE TABLE ai_sources (
  id CHAR(36) PRIMARY KEY,
  source_type VARCHAR(32) NOT NULL,
  source_title VARCHAR(200) NOT NULL,
  source_version VARCHAR(64) NULL,
  reviewer_name VARCHAR(100) NULL,
  institution_name VARCHAR(160) NULL,
  source_ref_id CHAR(36) NULL,
  published_at DATETIME NULL,
  CHECK (source_type IN ('PRESCRIPTION', 'LEAFLET', 'AUTHORIZED_FAMILY_CONTENT', 'SYSTEM_NOTICE'))
) ENGINE=InnoDB;

CREATE TABLE ai_citations (
  id CHAR(36) PRIMARY KEY,
  ai_message_id CHAR(36) NOT NULL,
  source_id CHAR(36) NOT NULL,
  excerpt VARCHAR(1000) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_ai_citation_message FOREIGN KEY (ai_message_id) REFERENCES ai_messages(id),
  CONSTRAINT fk_ai_citation_source FOREIGN KEY (source_id) REFERENCES ai_sources(id),
  UNIQUE KEY uk_message_source (ai_message_id, source_id)
) ENGINE=InnoDB;

CREATE INDEX idx_reminder_tasks_scheduled_status ON reminder_tasks (scheduled_at, status);
CREATE INDEX idx_alarm_status_level ON security_alarms (status, risk_level, triggered_at);
CREATE INDEX idx_audit_resource ON audit_logs (resource_type, resource_id, created_at);
CREATE INDEX idx_patient_doctor_active ON patient_doctor_relations (doctor_id, profile_id, status);
