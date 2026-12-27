-- 修复「代写档案转交本人」的历史数据。
--
-- 接收副本的语义是「本人确认接收」，应当落在接收人账号下作为本人型档案：
--   * profile_type = 'SELF'，owner_user_id = 接收人；
--   * dependent_relation 置空 —— 本人不需要"自己与自己的家属关系"。
--
-- 早期版本在复制副本时沿用了原档案的 DEPENDENT 类型与家属关系，
-- 于是接收人看到的是「被照护型 · 我照护的档案」，并多出一行指向自己的家属关系。
-- 这里按接收留痕（creation_reason）与归属差异（主要联系人不是创建人）识别这类副本，
-- 只修历史数据；新建接收已由服务端直接写入本人型。
UPDATE medication_profiles
   SET profile_type = 'SELF',
       owner_user_id = primary_contact_user_id,
       dependent_relation = NULL
 WHERE status = 'ACTIVE'
   AND profile_type = 'DEPENDENT'
   AND owner_user_id IS NULL
   AND primary_contact_user_id IS NOT NULL
   AND created_by IS NOT NULL
   AND primary_contact_user_id <> created_by
   AND creation_reason LIKE '%本人确认接收%';

-- 接收人此前没有当前档案时，把这份本人档案设为当前，避免列表有档案但首页仍为空。
UPDATE users u
  JOIN (
        SELECT owner_user_id, MIN(id) AS profile_id
          FROM medication_profiles
         WHERE profile_type = 'SELF' AND status = 'ACTIVE'
         GROUP BY owner_user_id
        HAVING COUNT(*) = 1
       ) p ON p.owner_user_id = u.id
   SET u.current_profile_id = p.profile_id
 WHERE u.current_profile_id IS NULL;
