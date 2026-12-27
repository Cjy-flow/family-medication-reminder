-- V39：档案类型收敛（删除 MIXED）+ 性别 / 身高 / 被照护家属关系
--
-- 背景：开题要求档案只区分本人型与被照护型；被照护型需标注与账号本人的家属关系，
-- 并补充性别、身高两项基础资料。三字段属于档案自身属性，与照护授权关系（family_relations）解耦。
--
-- 约定：
-- 1. V1 的 CHECK 是未命名约束，由 MySQL 自动命名；这里按 information_schema 的
--    CHECK_CLAUSE 定位后 DROP，不写死自动名，也不回头改 V1（Flyway checksum 会失败）。
-- 2. 必须先归并历史 MIXED，再收紧 CHECK，否则 UPDATE 会被新约束拒绝。
-- 3. 新增三列均可空：历史行没有这些值，NULL 即"未填写"，不回填假数据；
--    也不与 users.gender（账号性别）做关联，两者语义独立。
-- 4. 不新增权限码，不动 family_relations / care_authorizations。
-- 5. 前置条件：MySQL 8.0.16+（CHECK_CONSTRAINTS 与真正生效的 CHECK 从该版本起可用）。

-- ① 历史 MIXED → DEPENDENT（MIXED 的 owner_user_id 本就为 NULL，与 DEPENDENT 一致）
UPDATE medication_profiles
   SET profile_type = 'DEPENDENT'
 WHERE profile_type = 'MIXED';

-- ② 删除 V1 中 profile_type 的旧 CHECK（动态定位，不写死约束名）
--    information_schema.CHECK_CONSTRAINTS 只有约束名与表达式、没有 TABLE_NAME，
--    必须 JOIN TABLE_CONSTRAINTS 才能锁定到 medication_profiles 这一张表。
SET @drop_sql = (
    SELECT CONCAT('ALTER TABLE `medication_profiles` DROP CHECK `', cc.CONSTRAINT_NAME, '`')
      FROM information_schema.CHECK_CONSTRAINTS cc
      JOIN information_schema.TABLE_CONSTRAINTS tc
        ON tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA
       AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME
     WHERE cc.CONSTRAINT_SCHEMA = DATABASE()
       AND tc.TABLE_SCHEMA = DATABASE()
       AND tc.TABLE_NAME = 'medication_profiles'
       AND tc.CONSTRAINT_TYPE = 'CHECK'
       AND cc.CHECK_CLAUSE LIKE '%profile_type%'
     LIMIT 1
);
-- 定位不到时执行空操作，避免 PREPARE NULL 报错（例如有人手工删过约束）
SET @drop_sql = IFNULL(@drop_sql, 'SELECT 1');
PREPARE stmt FROM @drop_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ③ 收紧为两值，并显式命名，便于以后再次变更
ALTER TABLE medication_profiles
  ADD CONSTRAINT chk_mp_profile_type CHECK (profile_type IN ('SELF', 'DEPENDENT'));

-- ④ 三列 + 各自 CHECK。
--    性别只用 MALE/FEMALE 两值（图一只有男/女），NULL 表示历史未填，不需要第三个码。
--    家属关系存英文码而非中文，与 profile_type / status / users.gender 全用码的约定一致。
ALTER TABLE medication_profiles
  ADD COLUMN gender VARCHAR(16) NULL COMMENT '性别：MALE 男 / FEMALE 女；NULL 表示历史数据未填写' AFTER birth_date,
  ADD COLUMN height_cm INT NULL COMMENT '身高（cm，整数），取值 1~300' AFTER gender,
  ADD COLUMN dependent_relation VARCHAR(32) NULL COMMENT '被照护家属关系代码；仅 DEPENDENT 必填，SELF 恒为 NULL' AFTER height_cm,
  ADD CONSTRAINT chk_mp_gender CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE')),
  ADD CONSTRAINT chk_mp_height_cm CHECK (height_cm IS NULL OR (height_cm BETWEEN 1 AND 300)),
  ADD CONSTRAINT chk_mp_dependent_relation CHECK (
        dependent_relation IS NULL
        OR dependent_relation IN (
             'FATHER','MOTHER','HUSBAND','WIFE','SON','DAUGHTER',
             'OLDER_BROTHER','YOUNGER_BROTHER','OLDER_SISTER','YOUNGER_SISTER',
             'PATERNAL_GRANDFATHER','PATERNAL_GRANDMOTHER',
             'MATERNAL_GRANDFATHER','MATERNAL_GRANDMOTHER','OTHER'));
