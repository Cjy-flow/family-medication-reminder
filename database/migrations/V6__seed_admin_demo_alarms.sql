-- ============================================================================
-- 家庭用药提醒系统 · V6 管理端演示告警
--
-- 编号说明：本文件原编号为 V5，与同目录下的 V5__allow_inviting_unregistered_people.sql
--   撞号，Flyway 在校验阶段直接拒绝启动：
--     Found more than one migration with version 5
--   改号为 V6。之所以改自己而不是改对方：本文件当时尚未执行过，改号零风险；
--   另一份 V5 保留原号，避免它的校验和与可能存在的执行记录失配。
--   教训：新增迁移前先列一遍 database/migrations/ 的全部文件，不要只按上一个编号加一。
--
-- 用途：让管理后台的「安全告警处置」页在真实后端下有内容可处置。
--       V2 只灌了业务侧数据（档案/计划/提醒/记录），安全告警一张没灌，
--       于是 /admin/alarms 打开就是空的——而空列表容易被读成「系统没有安全问题」，
--       更关键的是：没有告警就验不了处置接口，那条链路等于没做。
--
-- 边界：全部为**虚构**数据，与 frontend/src/mock/dataset.js 的同名演示数据对齐。
--       内容是安全事件的类型描述，不含任何真实用户信息。
--
-- 沿用 V2 的守卫约定：账号或前置数据缺失时插入 0 行，
-- 不会因为数据缺失导致迁移失败、后端起不来。重复执行同样安全（前置计数为 0 才写入）。
--
-- id 用 d0000000-… 前缀，一眼可辨是演示数据，便于将来一次性清理。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 0. 取出依赖数据
-- ---------------------------------------------------------------------------
SET @demo     = (SELECT id FROM users WHERE username = 'demo');
SET @guardian = (SELECT id FROM users WHERE username = 'guardian');
SET @admin    = (SELECT id FROM users WHERE username = 'admin');
-- 处置记录的操作人必须是真实账号（operator_id 非空）；都没有时退回演示账号
SET @adminRef = COALESCE(@admin, @demo);

SET @elderProfile = (SELECT id FROM medication_profiles WHERE display_name LIKE '林爷爷%' LIMIT 1);
SET @selfProfile  = (SELECT id FROM medication_profiles WHERE display_name LIKE '林小雨%' LIMIT 1);
SET @sedative     = (SELECT id FROM medicines WHERE display_name LIKE '复方镇静片%' LIMIT 1);

SET @alarmsSeeded  = (SELECT COUNT(*) FROM security_alarms WHERE id LIKE 'd0000000-%');
SET @actionsSeeded = (SELECT COUNT(*) FROM alarm_actions WHERE id LIKE 'd0000000-%');

-- ---------------------------------------------------------------------------
-- 1. 三条告警：待处理 / 处理中 / 已关闭，覆盖列表的主要状态
-- ---------------------------------------------------------------------------

-- al-1 越权写入尝试：触发器是"未知账号"，库里没有对应的用户行，
-- 因此 trigger_user_id 留空——页面对空值显示「未知」，比编一个假账号更诚实。
INSERT INTO security_alarms (id, alarm_type, risk_level, trigger_user_id, target_profile_id, target_medicine_id,
                             request_summary, status, restriction_active, triggered_at)
SELECT 'd0000000-0000-4000-8000-000000000001', 'UNAUTHORIZED_WRITE_ATTEMPT', 'HIGH', NULL, @elderProfile, NULL,
       JSON_OBJECT('summary', '尝试在无照护授权的情况下写入用药提醒'), 'PENDING', TRUE,
       CONCAT(CURDATE(), ' 07:40:00')
WHERE @elderProfile IS NOT NULL AND @alarmsSeeded = 0;

-- al-2 特殊药品证明信息不完整：处理中，已有一条处置记录
INSERT INTO security_alarms (id, alarm_type, risk_level, trigger_user_id, target_profile_id, target_medicine_id,
                             request_summary, status, restriction_active, triggered_at)
SELECT 'd0000000-0000-4000-8000-000000000002', 'SPECIAL_MEDICINE_PROOF_INCOMPLETE', 'MEDIUM', @guardian,
       @elderProfile, @sedative,
       JSON_OBJECT('summary', '证明索引与医嘱机构信息存在不一致项'), 'PROCESSING', FALSE,
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 17:10:00')
WHERE @guardian IS NOT NULL AND @elderProfile IS NOT NULL AND @alarmsSeeded = 0;

-- al-3 普通用户输入特殊药品被阻止：已关闭，前端即时拦截后留痕
INSERT INTO security_alarms (id, alarm_type, risk_level, trigger_user_id, target_profile_id, target_medicine_id,
                             request_summary, status, restriction_active, triggered_at)
SELECT 'd0000000-0000-4000-8000-000000000003', 'SPECIAL_MEDICINE_SELF_INPUT_BLOCKED', 'LOW', @demo,
       @selfProfile, @sedative,
       JSON_OBJECT('summary', '普通用户尝试添加特殊药品提醒，前端即时提示并阻止提交'), 'CLOSED', FALSE,
       CONCAT(DATE_SUB(CURDATE(), INTERVAL 3 DAY), ' 11:05:00')
WHERE @demo IS NOT NULL AND @selfProfile IS NOT NULL AND @alarmsSeeded = 0;

-- ---------------------------------------------------------------------------
-- 2. 两条处置记录，对应上面 al-2 与 al-3 的当前状态
-- ---------------------------------------------------------------------------
INSERT INTO alarm_actions (id, alarm_id, operator_id, action, result_note, created_at)
SELECT 'd0000000-0000-4000-8000-0000000000a1', 'd0000000-0000-4000-8000-000000000002', @adminRef,
       'START_PROCESSING', '已开始核对证明与医嘱信息', CONCAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), ' 17:30:00')
WHERE @adminRef IS NOT NULL AND @actionsSeeded = 0
  AND EXISTS (SELECT 1 FROM security_alarms WHERE id = 'd0000000-0000-4000-8000-000000000002');

INSERT INTO alarm_actions (id, alarm_id, operator_id, action, result_note, created_at)
SELECT 'd0000000-0000-4000-8000-0000000000a2', 'd0000000-0000-4000-8000-000000000003', @adminRef,
       'CLOSE', '已确认为用户误操作并完成提示', CONCAT(DATE_SUB(CURDATE(), INTERVAL 3 DAY), ' 12:00:00')
WHERE @adminRef IS NOT NULL AND @actionsSeeded = 0
  AND EXISTS (SELECT 1 FROM security_alarms WHERE id = 'd0000000-0000-4000-8000-000000000003');
