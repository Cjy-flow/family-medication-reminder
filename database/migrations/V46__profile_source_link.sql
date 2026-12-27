-- 记录「转交副本」的来源档案。
--
-- 照护人可以先在自己账号下建一份被照护型档案，再随照护申请交给本人。
-- 本人确认接收后，系统会在本人账号里复制一份本人型档案（原件仍留在照护人账号）。
-- 没有来源字段时，照护人视角会同时看到「自己维护的被照护型档案」和「本人账号里的副本」，
-- 同一个人出现两条档案，当前档案、提醒与计划都容易挂错 id。
--
-- 只加列，不合并、不删除任何数据：副本属于接收人，照护人只是不该再把它当成另一份档案。
ALTER TABLE medication_profiles
  ADD COLUMN source_profile_id CHAR(36) NULL COMMENT '由家属代写档案转交生成的副本，记录原档案 id'
  AFTER creation_reason;

-- 回填历史副本：接收说明固定为「<代写人姓名> 代写，本人确认接收」，创建人是代写人。
-- 用创建人 + 被照护人姓名找回照护人账号下的原件；找不到就留空，不影响功能。
UPDATE medication_profiles c
  JOIN medication_profiles o
    ON o.created_by = c.created_by
   AND o.profile_type = 'DEPENDENT'
   AND o.status = 'ACTIVE'
   AND o.person_name = c.person_name
   AND o.primary_contact_user_id = c.created_by
   SET c.source_profile_id = o.id
 WHERE c.profile_type = 'SELF'
   AND c.creation_reason LIKE '%本人确认接收%'
   AND c.source_profile_id IS NULL;
