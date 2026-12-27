-- V41：家属主动申请照护 + 用药计划按授权关系直发。
--
-- 背景：原流程只有"档案主人发起邀请 → 家属认领接受"一个方向（family_invitations）。
-- 现实中更常见的是家属先发现老人需要照护，由家属发起申请、档案主人确认。
-- 两者方向相反，且申请时申请人还不知道对方有哪些档案（无从填写 profile_id），
-- 因此单独建表，让"共享哪份档案"留到审批那一刻由档案主人选定。
--
-- 计划直发不新造表：沿用 plan_invitations（计划码）承载内容，
-- 只是投递方式从"手输 16 位码"变成"按授权关系推送到对方消息中心"。

-- 1. 照护申请：申请人（家属）→ 被申请人（档案主人）
CREATE TABLE IF NOT EXISTS care_requests (
  id             CHAR(36) PRIMARY KEY,
  requester_id   CHAR(36) NOT NULL,
  target_user_id CHAR(36) NOT NULL,
  relation_type  VARCHAR(32) NOT NULL,
  note           VARCHAR(200) NULL,
  request_code   VARCHAR(32) NOT NULL,
  status         VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  -- 审批时才确定共享哪份档案；拒绝/待处理时为空
  profile_id     CHAR(36) NULL,
  relation_id    CHAR(36) NULL,
  expires_at     DATETIME NOT NULL,
  responded_at   DATETIME NULL,
  created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_care_request_code UNIQUE (request_code),
  CONSTRAINT fk_care_request_requester FOREIGN KEY (requester_id) REFERENCES users(id),
  CONSTRAINT fk_care_request_target FOREIGN KEY (target_user_id) REFERENCES users(id),
  CONSTRAINT fk_care_request_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT chk_care_request_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'REVOKED', 'EXPIRED')),
  KEY idx_care_request_target (target_user_id, status, created_at),
  KEY idx_care_request_requester (requester_id, status, created_at)
) ENGINE=InnoDB COMMENT='家属发起的照护申请，由档案主人凭码审批';

-- 2. 计划投递方式：CODE = 传统手输计划码；AUTHORIZATION = 按照护授权关系推送到对方消息中心
ALTER TABLE plan_invitations
  ADD COLUMN target_profile_id CHAR(36) NULL AFTER recipient_user_id,
  ADD COLUMN delivery VARCHAR(24) NOT NULL DEFAULT 'CODE' AFTER target_profile_id,
  ADD CONSTRAINT fk_plan_invitation_target_profile FOREIGN KEY (target_profile_id) REFERENCES medication_profiles(id),
  ADD CONSTRAINT chk_plan_invitation_delivery CHECK (delivery IN ('CODE', 'AUTHORIZATION'));
