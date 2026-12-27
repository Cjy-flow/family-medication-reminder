-- 原计划保留历史。已接收的旧邀请通过 plan_origins 识别发送人，无需回填。
ALTER TABLE medication_plans ADD COLUMN shared_by CHAR(36) NULL;
ALTER TABLE medication_plans ADD COLUMN plan_revision INT NOT NULL DEFAULT 0;
ALTER TABLE medication_plans ADD COLUMN withdrawn_at DATETIME NULL;
ALTER TABLE plan_invitations ADD COLUMN base_plan_id CHAR(36) NULL;
ALTER TABLE plan_invitations ADD COLUMN base_revision INT NULL;
ALTER TABLE plan_invitations ADD COLUMN change_kind VARCHAR(12) NULL;
ALTER TABLE plan_invitations ADD COLUMN before_json TEXT NULL;
CREATE INDEX idx_invitation_base ON plan_invitations(base_plan_id,accepted_by,closed_status);

-- 仅补齐旧版随档案接收时的来源。必须由成功审计中的请求 ID、接收账号及档案共同证明，
-- 且仅有一位发送人。无歧义证明缺失的记录保持原值，不按姓名、关系或药名推断。
UPDATE medication_plans p
JOIN medication_profiles f ON f.id=p.profile_id
JOIN (
    SELECT a.resource_id AS plan_id,c.profile_id,c.target_user_id,MIN(c.requester_id) AS sender
      FROM audit_logs a
      JOIN care_requests c ON c.id=JSON_UNQUOTE(JSON_EXTRACT(a.summary,'$.requestId'))
        AND c.target_user_id=a.actor_id AND c.status='APPROVED'
     WHERE a.action='CARE_PLAN_RECEIVE' AND a.result='SUCCESS'
     GROUP BY a.resource_id,c.profile_id,c.target_user_id
    HAVING COUNT(DISTINCT c.requester_id)=1
) matched ON matched.plan_id=p.id AND matched.profile_id=f.id AND matched.target_user_id=f.owner_user_id
SET p.shared_by=matched.sender
WHERE p.shared_by IS NULL AND p.care_pending=0 AND matched.sender<>f.owner_user_id;
