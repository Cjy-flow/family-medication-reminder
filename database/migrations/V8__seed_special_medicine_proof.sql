-- ============================================================================
-- 家庭用药提醒系统 · V8 管理端演示数据：特殊管理药品与证明复核
--
-- 编号说明：新增前先列过 database/migrations/ 全部文件，当前最大为 V7。
--
-- 用途：让「特殊药品证明复核」页有内容可复核，并把"特殊管理药品"这个概念
--       在库里真正立起来。V2 只灌了 3 个普通药品，既没有特殊药品分类，
--       也没有 special_medicine_catalog 记录——没有它，OTC 入口那条
--       "特殊药品必须走医嘱+复核"的闸门永远不会触发，等于没做。
--
-- 三个落位选择（都有依据，不是随手填的）：
-- 1) 是否特殊管理**由 catalog 判定**，药品表上没有标记位
--    （见 ReminderRepository.findPublishedMedicine 的 (spc.id IS NOT NULL) AS special）。
--    所以这里必须补的是 catalog 行，而不是去改药品状态。
-- 2) 处方状态用 PENDING_EFFECTIVE：与 mock 的约定一致——
--    "特殊管理药品审核通过后仍需证明复核，才允许生成正式提醒"。
-- 3) 处方版本的 schedule_rule 复用 OTC 那一套结构 {times, intervalDays, durationDays}，
--    取值对应 mock 里那条"每日 1 次、睡前、14 天"。复核通过后按同一套规则展开任务，
--    同一个药经两条路进来才不会在提醒页上表现不一致。
--
-- 顺带修复：V6 那两条告警的 target_medicine_id 当时取不到药品（V2 没有复方镇静片），
-- 末尾把它们回填到本脚本新建的特殊药品上——否则告警页会永远缺一行"药品 …"。
--
-- 沿用 V2/V6/V7 的守卫约定：账号或前置数据缺失时插入 0 行，重复执行同样安全。
-- id 统一 f0000000-… 前缀，便于将来一次性清理。
-- ============================================================================

SET @demo     = (SELECT id FROM users WHERE username = 'demo');
SET @guardian = (SELECT id FROM users WHERE username = 'guardian');
SET @doctor   = (SELECT id FROM users WHERE username = 'doctor');
SET @reviewer = (SELECT id FROM users WHERE username = 'reviewer');
SET @admin    = (SELECT id FROM users WHERE username = 'admin');
SET @adminRef    = COALESCE(@admin, @demo);
SET @reviewerRef = COALESCE(@reviewer, @admin, @demo);

SET @elderProfile = (SELECT id FROM medication_profiles WHERE display_name LIKE '林爷爷%' LIMIT 1);
SET @inst1        = (SELECT id FROM medical_institutions WHERE institution_code = 'DEMO-INST-001' LIMIT 1);
SET @docZhang     = 'e0000000-0000-4000-8000-000000000201';  -- 张明医生（开方）
SET @docReviewer  = 'e0000000-0000-4000-8000-000000000202';  -- 李文审核医生（审方）

SET @specialSeeded = (SELECT COUNT(*) FROM special_medicine_catalog WHERE id LIKE 'f0000000-%');
SET @docSeeded     = (SELECT COUNT(*) FROM doctor_profiles WHERE id LIKE 'f0000000-%');

-- ---------------------------------------------------------------------------
-- 1. 特殊管理药品：分类 → 分类版本 → 药品 → catalog
--    四步缺一不可：药品必须 JOIN 得到分类（MedicineRepository 用内连接），
--    而"是否特殊"只认 catalog。
-- ---------------------------------------------------------------------------
INSERT INTO medicine_categories (id, code, name, category_type, active_version, status, created_by)
SELECT 'cat-demo-special', 'DEMO-SPECIAL', '演示·特殊管理药品目录', 'SPECIAL', 1, 'ACTIVE', @adminRef
WHERE @adminRef IS NOT NULL AND @specialSeeded = 0;

INSERT INTO medicine_category_versions (id, category_id, version_number, basis, effective_from, created_by)
SELECT 'ccv-demo-special', 'cat-demo-special', 1, '演示数据：虚构目录依据，不具备法规效力', NOW(), @adminRef
WHERE @adminRef IS NOT NULL AND @specialSeeded = 0;

INSERT INTO medicines (id, generic_name, display_name, category_id, category_version, status, created_by)
SELECT 'med-demo-special-1', '复方镇静片（演示虚构药品）', '演示·复方镇静片', 'cat-demo-special', 1, 'PUBLISHED', @adminRef
WHERE @adminRef IS NOT NULL AND @specialSeeded = 0;

INSERT INTO special_medicine_catalog (id, medicine_id, regulatory_basis, effective_from, effective_to,
                                      status, maintained_by)
SELECT 'f0000000-0000-4000-8000-000000000001', 'med-demo-special-1',
       '演示数据：虚构管理依据，不具备法规效力', NOW(), NULL, 'ACTIVE', @adminRef
WHERE @adminRef IS NOT NULL AND @specialSeeded = 0;

-- ---------------------------------------------------------------------------
-- 2. 待审资质：把 guardian 补成第二个待审申请人
--    上一轮验收把 V7 里唯一的待审项消费掉了，「待审核」页签会空着——
--    而空页签看起来就像功能坏了。guardian 是演示库里唯一还没占用医生资料的账号。
-- ---------------------------------------------------------------------------
INSERT INTO doctor_profiles (id, user_id, real_name, department, title, credential_number_masked,
                             status, version, created_at, updated_at)
SELECT 'f0000000-0000-4000-8000-000000000201', @guardian, '王阿姨（演示）', '内科', '住院医师', '1103****7788',
       'PENDING', 0, CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 11:30:00'), NOW()
WHERE @guardian IS NOT NULL AND @docSeeded = 0;

INSERT INTO doctor_credential_reviews (id, doctor_id, reviewer_id, action, comment, created_at)
SELECT 'f0000000-0000-4000-8000-000000000202', 'f0000000-0000-4000-8000-000000000201', @adminRef,
       'SUBMITTED', NULL, CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 11:30:00')
WHERE @adminRef IS NOT NULL AND @docSeeded = 0;

INSERT INTO doctor_institution_bindings (id, doctor_id, institution_id, is_primary, status, created_at)
SELECT 'f0000000-0000-4000-8000-000000000203', 'f0000000-0000-4000-8000-000000000201', @inst1, TRUE, 'PENDING',
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 11:30:00')
WHERE @inst1 IS NOT NULL AND @docSeeded = 0;

-- ---------------------------------------------------------------------------
-- 3. 特殊药品处方：先插处方（current_version_id 留空，否则外键指向还不存在的版本）
--    → 插版本 → 回填 current_version_id → 补一条审方记录
-- ---------------------------------------------------------------------------
SET @rxSeeded = (SELECT COUNT(*) FROM prescriptions WHERE id LIKE 'f0000000-%');

INSERT INTO prescriptions (id, profile_id, doctor_id, institution_id, current_version_id, status,
                           effective_from, effective_to, created_by, created_at, updated_at, version)
SELECT 'f0000000-0000-4000-8000-000000000301', @elderProfile, @docZhang, @inst1, NULL, 'PENDING_EFFECTIVE',
       NULL, NULL, @doctor, CONCAT(DATE_SUB(CURDATE(), INTERVAL 5 DAY), ' 09:20:00'), NOW(), 0
WHERE @elderProfile IS NOT NULL AND @inst1 IS NOT NULL AND @doctor IS NOT NULL AND @rxSeeded = 0;

INSERT INTO prescription_versions (id, prescription_id, version_number, medicine_id, dosage_text,
                                   frequency_text, schedule_rule, duration_days, notes, created_by, created_at)
SELECT 'f0000000-0000-4000-8000-000000000302', 'f0000000-0000-4000-8000-000000000301', 1,
       'med-demo-special-1', '每次 1 片（演示虚构剂量，仅作数据演示）', '每日 1 次',
       JSON_OBJECT('times', JSON_ARRAY('21:00'), 'intervalDays', 1, 'durationDays', 14),
       14, '演示数据：医嘱内容为虚构文本，不构成用药建议', @doctor,
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 5 DAY), ' 09:20:00')
WHERE @doctor IS NOT NULL AND @rxSeeded = 0;

UPDATE prescriptions SET current_version_id = 'f0000000-0000-4000-8000-000000000302'
 WHERE id = 'f0000000-0000-4000-8000-000000000301' AND current_version_id IS NULL;

-- 审方人必须是另一位医生（表注释：服务层要校验审核人与创建医生不同），
-- 这里用李文审核医生——他正是持有 REVIEW_DOCTOR 角色的那位。
INSERT INTO prescription_reviews (id, prescription_version_id, reviewer_doctor_id, decision, opinion, reviewed_at)
SELECT 'f0000000-0000-4000-8000-000000000303', 'f0000000-0000-4000-8000-000000000302', @docReviewer,
       'APPROVED', '剂量与适应症相符；特殊管理药品，需完成证明复核后方可生成提醒',
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 4 DAY), ' 10:05:00')
WHERE @rxSeeded = 0 AND EXISTS (SELECT 1 FROM prescription_versions WHERE id = 'f0000000-0000-4000-8000-000000000302');

-- ---------------------------------------------------------------------------
-- 4. 证明申请：监护人替老人提交，等待复核
-- ---------------------------------------------------------------------------
SET @reqSeeded = (SELECT COUNT(*) FROM special_medicine_requests WHERE id LIKE 'f0000000-%');

INSERT INTO special_medicine_requests (id, profile_id, applicant_id, prescription_id, proof_file_key,
                                       proof_file_hash, stated_institution_name, stated_doctor_name,
                                       stated_effective_to, status, created_at)
SELECT 'f0000000-0000-4000-8000-000000000401', @elderProfile, @guardian,
       'f0000000-0000-4000-8000-000000000301', 'proof/demo-special-01.pdf', 'DEMO-HASH-SPECIAL-01',
       '演示市第一社区医院', '张明（演示）', DATE_ADD(NOW(), INTERVAL 15 DAY), 'PENDING',
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 2 DAY), ' 16:40:00')
WHERE @elderProfile IS NOT NULL AND @guardian IS NOT NULL AND @reqSeeded = 0;

-- ---------------------------------------------------------------------------
-- 5. 回填 V6 两条告警的目标药品
--    当时 V2 里没有复方镇静片，@sedative 取到空值，告警页因此少了一行"药品 …"。
-- ---------------------------------------------------------------------------
UPDATE security_alarms SET target_medicine_id = 'med-demo-special-1'
 WHERE id IN ('d0000000-0000-4000-8000-000000000002', 'd0000000-0000-4000-8000-000000000003')
   AND target_medicine_id IS NULL
   AND EXISTS (SELECT 1 FROM medicines WHERE id = 'med-demo-special-1');
