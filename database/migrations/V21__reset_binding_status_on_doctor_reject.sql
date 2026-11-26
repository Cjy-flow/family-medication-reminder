-- ============================================================================
-- 家庭用药提醒系统 · V21 订正被资质驳回连带标成「已驳回」的机构绑定
--
-- 背景：此前审批驳回资质时，会把主执业机构绑定一并写成 REJECTED，
-- 资质页因此在在册医院旁边显示「已驳回」——仿佛这家医院被否掉了。
-- 驳回的对象是申请人的材料，机构本身不参与审核，绑定应停在 PENDING，
-- 等申请人改完资料重新提交时再随资质一起审。
--
-- 只订正尚未通过的资质：已通过的档案，绑定本来就该是 APPROVED。
-- 新数据由 AdminService 保证——驳回不再写绑定状态。
-- ============================================================================

UPDATE doctor_institution_bindings b
  JOIN doctor_profiles d ON d.id = b.doctor_id
   SET b.status = 'PENDING',
       b.valid_from = NULL,
       b.valid_to = NULL,
       b.reviewed_by = NULL,
       b.reviewed_at = NULL
 WHERE b.status = 'REJECTED'
   AND d.status <> 'APPROVED';
