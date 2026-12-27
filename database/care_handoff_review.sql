-- 只读核对，适用于 V50 及之后版本。按申请、原档案、实际接收档案和计划逐行列出。
-- 同一对账号可能有多次补发。不要用名称匹配，也不要将 LEFT JOIN 的空行当作一份计划。
SELECT c.id AS request_id, c.status AS request_status, c.plans_only,
       c.requester_id, c.target_user_id, c.relation_id, r.status AS relation_status,
       c.offered_profile_id, c.profile_id AS received_id, pr.owner_user_id AS received_owner,
       pr.source_profile_id AS legacy_source_id,
       CASE WHEN c.plan_bundle IS NULL THEN 0
            ELSE 1+LENGTH(c.plan_bundle)-LENGTH(REPLACE(c.plan_bundle, ',', '')) END AS attached_count,
       p.profile_id AS actual_plan_profile, p.id AS plan_id, p.status AS plan_status,
       p.reminder_enabled, p.start_date, p.end_date, p.deleted_at,
       (SELECT MIN(t.scheduled_at) FROM reminder_tasks t
         WHERE t.plan_id=p.id AND t.status='PENDING' AND t.scheduled_at>=CURRENT_TIMESTAMP) AS next_pending
FROM care_requests c
LEFT JOIN family_relations r ON r.id=c.relation_id
LEFT JOIN medication_profiles pr ON pr.id=c.profile_id
LEFT JOIN medication_plans p ON p.profile_id IN (c.offered_profile_id,c.profile_id)
WHERE c.offered_profile_id IS NOT NULL
ORDER BY c.created_at DESC, c.id, p.profile_id, p.id;

-- 后续新录入计划使用原有邀请与来源表，独立核对绑定与接收对象。
SELECT i.id, i.provider_user_id, i.recipient_user_id, i.target_profile_id,
       i.accepted_by, i.accepted_profile_id, i.start_reminder, i.expires_at,
       o.plan_id, p.profile_id, p.reminder_enabled
FROM plan_invitations i
LEFT JOIN plan_origins o ON o.invitation_id=i.id
LEFT JOIN medication_plans p ON p.id=o.plan_id
WHERE i.delivery='AUTHORIZATION'
ORDER BY i.created_at DESC;
