-- V31：下线医生角色后的历史冗余表清理。
--
-- 背景：V27 已删除 DOCTOR / REVIEW_DOCTOR 角色并移除全部医生入口；
-- Web 端收敛为纯管理后台、用户端只保留微信小程序后，以下三张表不再有任何活跃业务路径：
--   doctor_institution_bindings 医生执业机构绑定
--   doctor_credential_reviews   医生资质审核流水
--   special_medicine_requests   特殊药品证明申请
--
-- 保留 doctor_profiles / patient_doctor_relations / prescriptions /
-- prescription_versions / prescription_reviews：这些表仍被小程序档案列表与
-- AI 问答的医嘱上下文读取，删除会导致接口 500。
--
-- 使用 IF EXISTS：部分部署（含当前本机库）在 V27 之后已手工清理过前两张表，
-- 迁移必须在这两种状态下都能成功执行。

-- medication_plans.special_request_id 是唯一一条从保留表指向待删表的外键（V1 的 fk_plan_special_request）。
-- 光把数据置 NULL 不够，MySQL 仍会因外键定义存在而拒绝 DROP，必须先删除约束本身。
UPDATE medication_plans
   SET special_request_id = NULL
 WHERE special_request_id IS NOT NULL;

ALTER TABLE medication_plans DROP FOREIGN KEY fk_plan_special_request;

DROP TABLE IF EXISTS doctor_institution_bindings;
DROP TABLE IF EXISTS doctor_credential_reviews;
DROP TABLE IF EXISTS special_medicine_requests;
