-- V40：档案增加「姓名」字段
--
-- 背景：新建档案原来只有「档案名称」（用于区分多份档案，如「李二的用药档案」），
-- 缺少档案对应人员本身的姓名。姓名与 users.real_name（实名认证字段，AES 密文）无关：
-- 这里只是档案里记录的人员称呼，不做实名核验，也不加密。
--
-- 约定：
-- 1. 可空：历史档案没有姓名，列表与详情按「未填写」展示，不回填假数据；
-- 2. 新建接口要求必填，由 CreateProfileRequest 的 @NotBlank 保证；
-- 3. 不加 CHECK：姓名是自由文本（含少数民族姓名、外文名等），只限长度。

ALTER TABLE medication_profiles
  ADD COLUMN person_name VARCHAR(50) NULL COMMENT '档案对应人员姓名，如：李二' AFTER display_name;
