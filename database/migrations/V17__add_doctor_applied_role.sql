-- ============================================================================
-- 家庭用药提醒系统 · V17 医生资质申请的身份类型
--
-- 背景：资质申请此前只有一种结果——成为「医生」。现在要区分两个互斥的目标身份：
--   DOCTOR         普通医生：可开具医嘱、编辑处方药与非处方药用药计划
--   REVIEW_DOCTOR  审核医生：只审核医嘱，不能开具或修改医嘱
--
-- 为什么放在 doctor_profiles 而不是新造一张申请表：
-- 与 V7 的落位一致，"资质申请"由 doctor_profiles.status 表达（PENDING = 待审）。
-- 一个账号只有一份医生资料（user_id 唯一），申请的身份就是这份资料的身份；
-- 另造申请表会让"这个账号到底在申请什么"出现两个答案。
--
-- 互斥规则由 DoctorService 在提交时判定，这里只保证数据层能表达这个字段。
-- ============================================================================

ALTER TABLE doctor_profiles
  ADD COLUMN applied_role VARCHAR(24) NOT NULL DEFAULT 'DOCTOR' AFTER credential_number_masked;

-- 存量数据回填：已经持有审核医生角色的账号，其资质身份应为审核医生。
-- 不回填的话，审核医生会在页面上显示成"普通医生"，而界面正是按这一列展示的。
UPDATE doctor_profiles d
   SET d.applied_role = 'REVIEW_DOCTOR'
 WHERE EXISTS (
   SELECT 1 FROM user_roles ur
    WHERE ur.user_id = d.user_id AND ur.role_code = 'REVIEW_DOCTOR'
 );

ALTER TABLE doctor_profiles
  ADD CONSTRAINT chk_doctor_applied_role CHECK (applied_role IN ('DOCTOR', 'REVIEW_DOCTOR'));
