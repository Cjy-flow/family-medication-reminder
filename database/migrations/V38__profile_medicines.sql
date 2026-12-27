-- V38：档案内药品资料（开题「用药档案 / 药品信息管理 / 30 天有效期预警」）
--
-- 背景：原系统只有管理员维护的公共药品目录 medicines，普通用户无法在档案里
-- 维护"自己有哪些药、批号、有效期"。有效期与库存挂在 medication_plans 上，
-- 没有用药计划时就没有药品资料可维护。本迁移补上档案级药品资料表。
--
-- 设计约定：
-- 1. 药品资料按档案存放，与公共目录解耦：
--    - medicine_id 非空 = 来自目录（扫码命中或手动选择），仍保存用户核对后的自有副本；
--    - medicine_id 为空 = 目录未收录、用户纯手动录入，barcode 仍保留以便再次核对。
-- 2. 不新增库存字段：库存/剩余量属于用药计划语义，已在 medication_plans 上，
--    档案内药品只记录"有什么药 + 有效期"，避免两处库存台账。
-- 3. 不改公共目录 medicines：目录由管理员维护，普通用户无权写入。
-- 4. 不新增权限码，避免改 care_authorizations 的 CHECK 约束（MySQL 改 CHECK 风险高）。

CREATE TABLE profile_medicines (
  id            CHAR(36)        NOT NULL PRIMARY KEY,
  profile_id    CHAR(36)        NOT NULL,
  medicine_id   CHAR(36)        NULL,
  display_name  VARCHAR(160)    NOT NULL COMMENT '用户核对后保存的药名；手动录入时必填',
  barcode       VARCHAR(64)     NULL COMMENT '扫码得到的条码，保留以便再次核对',
  spec          VARCHAR(120)    NULL COMMENT '规格，与目录 V34.spec 对齐',
  batch_no      VARCHAR(64)     NULL COMMENT '批号，与目录 V34.batch_no 对齐',
  expiry_date   DATE            NULL COMMENT '有效期，30 天预警的核心字段',
  status        VARCHAR(24)     NOT NULL DEFAULT 'ACTIVE',
  created_by    CHAR(36)        NOT NULL,
  created_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT fk_pm_profile FOREIGN KEY (profile_id) REFERENCES medication_profiles(id),
  CONSTRAINT fk_pm_medicine FOREIGN KEY (medicine_id) REFERENCES medicines(id),
  CONSTRAINT fk_pm_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CONSTRAINT chk_pm_status CHECK (status IN ('ACTIVE', 'REMOVED'))
) ENGINE=InnoDB COMMENT='档案内药品资料，软删除用 status=REMOVED';

CREATE INDEX idx_pm_profile ON profile_medicines (profile_id, status);
CREATE INDEX idx_pm_expiry ON profile_medicines (expiry_date);
