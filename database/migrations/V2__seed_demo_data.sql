-- ============================================================================
-- 家庭用药提醒系统 · V2 演示种子数据
--
-- 用途：让「受控问答」有可依据的已审核资料，并让登录页列出的演示账号在真实后端可用。
--
-- 边界：全部为**虚构**数据（药品名带「演示·」前缀，说明书刻意不含用法用量），
--       符合项目约定「演示数据必须为虚构数据」与「系统不提供剂量建议」。
--
-- 四个设计要点（都是为了让这个脚本在任何情况下都不会把后端起坏）：
-- 1) 账号不由本脚本创建。BCrypt 摘要只能由应用生成，账号统一走后端
--    POST /api/v1/auth/register 注册（见 backend/README.md）。
-- 2) 每条写入都带 WHERE 守卫。演示账号或前置数据缺失时插入 0 行，
--    不会因为数据缺失导致迁移失败、后端起不来。
-- 3) roles 表由后端 BootstrapDataConfiguration（CommandLineRunner）写入，
--    而 CommandLineRunner 在 Flyway **之后**执行。全新库上这里查不到角色，
--    因此授予角色一律加 EXISTS 守卫。
-- 4) 提醒任务用 CURDATE() 相对生成，所以无论哪天执行，「今日用药提醒」都成立。
-- 另外这里不写 USE <库名>：库名不应硬编码在迁移脚本里，Flyway 已经连到目标库。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 0. 取出演示账号 id
-- ---------------------------------------------------------------------------
SET @demo     = (SELECT id FROM users WHERE username = 'demo');
SET @guardian = (SELECT id FROM users WHERE username = 'guardian');
SET @reviewer = (SELECT id FROM users WHERE username = 'reviewer');
SET @admin    = (SELECT id FROM users WHERE username = 'admin');
-- 维护人取管理员、审核人取审核医生；都没有时退回演示账号，保证外键非空
SET @adminRef    = COALESCE(@admin, @demo);
SET @reviewerRef = COALESCE(@reviewer, @admin, @demo);

-- 显示名与前端登录页保持一致（frontend/src/mock/dataset.js 的 demoAccounts）
UPDATE users SET display_name = '林小雨（演示）'       WHERE username = 'demo';
UPDATE users SET display_name = '王阿姨（演示）'       WHERE username = 'guardian';
UPDATE users SET display_name = '张明医生（演示）'     WHERE username = 'doctor';
UPDATE users SET display_name = '李文审核医生（演示）' WHERE username = 'reviewer';
UPDATE users SET display_name = '系统管理员（演示）'   WHERE username = 'admin';

-- ---------------------------------------------------------------------------
-- 1. 补齐角色：register 接口只授予 USER
-- ---------------------------------------------------------------------------
INSERT INTO user_roles (user_id, role_code, granted_by, granted_at)
SELECT u.id, 'DOCTOR', NULL, NOW()
  FROM users u
 WHERE u.username IN ('doctor', 'reviewer')
   AND EXISTS (SELECT 1 FROM roles WHERE code = 'DOCTOR')
   AND NOT EXISTS (SELECT 1 FROM user_roles x WHERE x.user_id = u.id AND x.role_code = 'DOCTOR');

INSERT INTO user_roles (user_id, role_code, granted_by, granted_at)
SELECT u.id, 'REVIEW_DOCTOR', NULL, NOW()
  FROM users u
 WHERE u.username = 'reviewer'
   AND EXISTS (SELECT 1 FROM roles WHERE code = 'REVIEW_DOCTOR')
   AND NOT EXISTS (SELECT 1 FROM user_roles x WHERE x.user_id = u.id AND x.role_code = 'REVIEW_DOCTOR');

INSERT INTO user_roles (user_id, role_code, granted_by, granted_at)
SELECT u.id, 'ADMIN', NULL, NOW()
  FROM users u
 WHERE u.username = 'admin'
   AND EXISTS (SELECT 1 FROM roles WHERE code = 'ADMIN')
   AND NOT EXISTS (SELECT 1 FROM user_roles x WHERE x.user_id = u.id AND x.role_code = 'ADMIN');

-- ---------------------------------------------------------------------------
-- 2. 药品分类
-- ---------------------------------------------------------------------------
INSERT INTO medicine_categories (id, code, name, category_type, active_version, status, created_by)
SELECT 'cat-demo-otc', 'DEMO-OTC', '演示·非处方药目录', 'OTC', 1, 'ACTIVE', @adminRef
 WHERE @adminRef IS NOT NULL;

INSERT INTO medicine_categories (id, code, name, category_type, active_version, status, created_by)
SELECT 'cat-demo-rx', 'DEMO-RX', '演示·处方药目录', 'PRESCRIPTION', 1, 'ACTIVE', @adminRef
 WHERE @adminRef IS NOT NULL;

-- 分类版本：药品的 category_version 指向这里的版本号
INSERT INTO medicine_category_versions (id, category_id, version_number, basis, effective_from, created_by)
SELECT 'ccv-demo-otc', 'cat-demo-otc', 1, '演示数据：虚构目录依据，不具备法规效力', NOW(), @adminRef
 WHERE @adminRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicine_categories WHERE id = 'cat-demo-otc');

INSERT INTO medicine_category_versions (id, category_id, version_number, basis, effective_from, created_by)
SELECT 'ccv-demo-rx', 'cat-demo-rx', 1, '演示数据：虚构目录依据，不具备法规效力', NOW(), @adminRef
 WHERE @adminRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicine_categories WHERE id = 'cat-demo-rx');

-- ---------------------------------------------------------------------------
-- 3. 药品与说明书
--    这一段是「受控问答」的关键：说明书属于**公共已审核资料**，不绑定个人档案，
--    所以账号即使还没有用药档案，问答也能依据它作答（见 AiAuthorizedContextRepository）。
--    内容刻意只写适应症与注意事项，不写用法用量——系统边界是不给剂量建议。
-- ---------------------------------------------------------------------------
INSERT INTO medicines (id, generic_name, display_name, category_id, category_version, status, created_by)
SELECT 'med-demo-1', '对乙酰氨基酚', '演示·对乙酰氨基酚片', 'cat-demo-otc', 1, 'PUBLISHED', @adminRef
 WHERE @adminRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicine_categories WHERE id = 'cat-demo-otc');

INSERT INTO medicines (id, generic_name, display_name, category_id, category_version, status, created_by)
SELECT 'med-demo-2', '布洛芬', '演示·布洛芬缓释胶囊', 'cat-demo-otc', 1, 'PUBLISHED', @adminRef
 WHERE @adminRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicine_categories WHERE id = 'cat-demo-otc');

INSERT INTO medicines (id, generic_name, display_name, category_id, category_version, status, created_by)
SELECT 'med-demo-3', '阿莫西林', '演示·阿莫西林胶囊', 'cat-demo-rx', 1, 'PUBLISHED', @adminRef
 WHERE @adminRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicine_categories WHERE id = 'cat-demo-rx');

INSERT INTO medicine_leaflets (id, medicine_id, title, content, version_label, reviewed_by, published_at, status)
SELECT 'lf-demo-1', 'med-demo-1', '演示·对乙酰氨基酚片 说明书 v1.0',
'【药品名称】演示·对乙酰氨基酚片（通用名：对乙酰氨基酚）
【适应症】用于缓解普通感冒或流行性感冒引起的发热，也用于缓解轻至中度疼痛。
【注意事项】
1. 本说明书为教学演示用虚构文本，不构成任何用药依据。
2. 用法用量、疗程与禁忌须遵医生医嘱或咨询药师，本系统不提供剂量建议。
3. 服药期间如出现皮疹、恶心等不适，应停止服用并及时就医。
【储存】密封，置阴凉干燥处保存。
【版本】v1.0（演示数据）',
'v1.0', @reviewerRef, NOW(), 'PUBLISHED'
 WHERE @reviewerRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-1');

INSERT INTO medicine_leaflets (id, medicine_id, title, content, version_label, reviewed_by, published_at, status)
SELECT 'lf-demo-2', 'med-demo-2', '演示·布洛芬缓释胶囊 说明书 v1.0',
'【药品名称】演示·布洛芬缓释胶囊（通用名：布洛芬）
【适应症】用于缓解轻至中度疼痛，如头痛、关节痛、牙痛；也用于普通感冒引起的发热。
【注意事项】
1. 本说明书为教学演示用虚构文本，不构成任何用药依据。
2. 用法用量、疗程与禁忌须遵医生医嘱或咨询药师，本系统不提供剂量建议。
3. 有消化道溃疡史或对本品过敏者应提前告知医生。
【储存】密封，置阴凉干燥处保存。
【版本】v1.0（演示数据）',
'v1.0', @reviewerRef, NOW(), 'PUBLISHED'
 WHERE @reviewerRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-2');

INSERT INTO medicine_leaflets (id, medicine_id, title, content, version_label, reviewed_by, published_at, status)
SELECT 'lf-demo-3', 'med-demo-3', '演示·阿莫西林胶囊 说明书 v1.0',
'【药品名称】演示·阿莫西林胶囊（通用名：阿莫西林）
【适应症】用于敏感菌所致的呼吸道、泌尿道等感染。
【注意事项】
1. 本说明书为教学演示用虚构文本，不构成任何用药依据。
2. 本品为处方药，必须凭医生医嘱使用，用法用量与疗程一律以医嘱为准。
3. 使用前须确认无青霉素类过敏史，出现过敏反应应立即就医。
【储存】密封，置阴凉干燥处保存。
【版本】v1.0（演示数据）',
'v1.0', @reviewerRef, NOW(), 'PUBLISHED'
 WHERE @reviewerRef IS NOT NULL AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-3');

-- ---------------------------------------------------------------------------
-- 4. 用药档案
--    林小雨：demo 账号本人；林爷爷：guardian 账号照护的被照护人。
-- ---------------------------------------------------------------------------
INSERT INTO medication_profiles (id, owner_user_id, profile_type, display_name, birth_date,
                                 primary_contact_user_id, created_by, creation_reason, status)
SELECT 'p-demo-self', @demo, 'SELF', '林小雨（演示）', '1995-06-01', @demo, @demo,
       '演示数据初始化：本人用药档案', 'ACTIVE'
 WHERE @demo IS NOT NULL;

INSERT INTO medication_profiles (id, owner_user_id, profile_type, display_name, birth_date,
                                 primary_contact_user_id, created_by, creation_reason, status)
SELECT 'p-demo-elder', @guardian, 'DEPENDENT', '林爷爷（演示）', '1948-03-15', @guardian, @guardian,
       '演示数据初始化：家庭照护的被照护人档案', 'ACTIVE'
 WHERE @guardian IS NOT NULL;

-- ---------------------------------------------------------------------------
-- 5. 用药计划
--    schedule_rule 是 NOT NULL 的 JSON 列，把每日时间点与服药间隔一起写进去。
-- ---------------------------------------------------------------------------
INSERT INTO medication_plans (id, profile_id, medicine_id, source_type, created_by,
                              dosage_text, frequency_text, schedule_rule, start_date, end_date, status)
SELECT 'plan-demo-1', 'p-demo-self', 'med-demo-1', 'SELF_OTC', @demo,
       '一次一片，饭后服', '每日 2 次（08:00、20:00）',
       '{"times":["08:00","20:00"],"intervalDays":1,"durationDays":7}',
       CURDATE(), DATE_ADD(CURDATE(), INTERVAL 6 DAY), 'ACTIVE'
 WHERE @demo IS NOT NULL
   AND EXISTS (SELECT 1 FROM medication_profiles WHERE id = 'p-demo-self')
   AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-1');

INSERT INTO medication_plans (id, profile_id, medicine_id, source_type, created_by,
                              dosage_text, frequency_text, schedule_rule, start_date, end_date, status)
SELECT 'plan-demo-2', 'p-demo-self', 'med-demo-2', 'SELF_OTC', @demo,
       '一次一粒，餐后服', '每 2 天 1 次（12:00）',
       '{"times":["12:00"],"intervalDays":2,"durationDays":7}',
       CURDATE(), DATE_ADD(CURDATE(), INTERVAL 6 DAY), 'ACTIVE'
 WHERE @demo IS NOT NULL
   AND EXISTS (SELECT 1 FROM medication_profiles WHERE id = 'p-demo-self')
   AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-2');

INSERT INTO medication_plans (id, profile_id, medicine_id, source_type, created_by,
                              dosage_text, frequency_text, schedule_rule, start_date, end_date, status)
SELECT 'plan-demo-3', 'p-demo-elder', 'med-demo-3', 'GUARDIAN_OTC', @guardian,
       '一次一粒，饭后服', '每日 1 次（09:00）',
       '{"times":["09:00"],"intervalDays":1,"durationDays":7}',
       CURDATE(), DATE_ADD(CURDATE(), INTERVAL 6 DAY), 'ACTIVE'
 WHERE @guardian IS NOT NULL
   AND EXISTS (SELECT 1 FROM medication_profiles WHERE id = 'p-demo-elder')
   AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-3');

-- ---------------------------------------------------------------------------
-- 6. 提醒任务：从今天起 7 天
--    用 CURDATE() 相对生成——无论哪天执行，「今日用药提醒」都成立。
--    今天 08:00 那一剂记为已服用，其余为待服用；昨天各补一条漏服，便于日历与记录页展示。
-- ---------------------------------------------------------------------------
-- 计划 1：每日 08:00 / 20:00（今天 08:00 已完成）
INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status)
SELECT CONCAT('rt-d1-', d.n, '-', s.slot), 'plan-demo-1',
       CAST(CONCAT(DATE_ADD(CURDATE(), INTERVAL d.n DAY), ' ', s.at_time) AS DATETIME),
       CASE WHEN d.n = 0 AND s.at_time = '08:00:00' THEN 'COMPLETED' ELSE 'PENDING' END
  FROM (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
        UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6) d
  CROSS JOIN (SELECT '08:00:00' AS at_time, '0800' AS slot
              UNION ALL SELECT '20:00:00', '2000') s
 WHERE EXISTS (SELECT 1 FROM medication_plans WHERE id = 'plan-demo-1');

-- 计划 2：每 2 天 12:00（第 0、2、4、6 天有任务）
INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status)
SELECT CONCAT('rt-d2-', d.n), 'plan-demo-2',
       CAST(CONCAT(DATE_ADD(CURDATE(), INTERVAL d.n DAY), ' 12:00:00') AS DATETIME), 'PENDING'
  FROM (SELECT 0 AS n UNION ALL SELECT 2 UNION ALL SELECT 4 UNION ALL SELECT 6) d
 WHERE EXISTS (SELECT 1 FROM medication_plans WHERE id = 'plan-demo-2');

-- 计划 3：每日 09:00（林爷爷）
INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status)
SELECT CONCAT('rt-d3-', d.n), 'plan-demo-3',
       CAST(CONCAT(DATE_ADD(CURDATE(), INTERVAL d.n DAY), ' 09:00:00') AS DATETIME), 'PENDING'
  FROM (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
        UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6) d
 WHERE EXISTS (SELECT 1 FROM medication_plans WHERE id = 'plan-demo-3');

-- 昨天的漏服（便于日历与服药记录页有内容可看）
INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status)
SELECT 'rt-d1-y-0800', 'plan-demo-1',
       CAST(CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 08:00:00') AS DATETIME), 'MISSED'
 WHERE EXISTS (SELECT 1 FROM medication_plans WHERE id = 'plan-demo-1');

INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status)
SELECT 'rt-d3-y-0900', 'plan-demo-3',
       CAST(CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 09:00:00') AS DATETIME), 'COMPLETED'
 WHERE EXISTS (SELECT 1 FROM medication_plans WHERE id = 'plan-demo-3');

-- ---------------------------------------------------------------------------
-- 7. 服药记录：追加式事实记录，只插入不修改
-- ---------------------------------------------------------------------------
INSERT INTO medication_records (id, reminder_task_id, action, actor_id, actor_role, actual_at, note)
SELECT 'mr-demo-1', 'rt-d1-0-0800', 'TAKEN', @demo, 'USER',
       CAST(CONCAT(CURDATE(), ' 08:05:00') AS DATETIME), '演示数据：按时服用'
 WHERE @demo IS NOT NULL AND EXISTS (SELECT 1 FROM reminder_tasks WHERE id = 'rt-d1-0-0800');

INSERT INTO medication_records (id, reminder_task_id, action, actor_id, actor_role, actual_at, note)
SELECT 'mr-demo-2', 'rt-d1-y-0800', 'MISSED', @demo, 'USER',
       CAST(CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 20:00:00') AS DATETIME), '演示数据：超时未确认，自动判定漏服'
 WHERE @demo IS NOT NULL AND EXISTS (SELECT 1 FROM reminder_tasks WHERE id = 'rt-d1-y-0800');

INSERT INTO medication_records (id, reminder_task_id, action, actor_id, actor_role, actual_at, note)
SELECT 'mr-demo-3', 'rt-d3-y-0900', 'TAKEN', @guardian, 'USER',
       CAST(CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 09:10:00') AS DATETIME), '演示数据：监护人代确认'
 WHERE @guardian IS NOT NULL AND EXISTS (SELECT 1 FROM reminder_tasks WHERE id = 'rt-d3-y-0900');
