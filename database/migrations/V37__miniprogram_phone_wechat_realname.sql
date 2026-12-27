-- V37：小程序手机号登录 / 微信登录 / 实名认证
--
-- 背景：原账号体系只有「用户名 + 密码」，小程序端按毕设演示方案改为
-- 「手机号 + 短信验证码」为主通道，并支持微信授权登录后绑定手机号、实名认证。
--
-- 存储约定：
-- 1. 手机号与身份证号属于敏感个人信息，沿用 CryptoService 的 AES-256-GCM
--    加密后存库（带 v1: 前缀），另存一份不可逆的 HMAC-SHA256 查找列，
--    用于"同一手机号/证件号只能对应一个账号"的唯一约束与等值查询。
-- 2. 展示列只存脱敏值（138****8000、陈**、4****1234），接口不回传明文。
-- 3. 短信验证码不存明文：code_cipher 为加密后的验证码，消费后置 consumed_at，
--    过期或错误次数超限后不可再用。

ALTER TABLE users
  ADD COLUMN phone VARCHAR(255) NULL COMMENT '手机号（AES-256-GCM 密文）',
  ADD COLUMN phone_hash VARCHAR(64) NULL COMMENT '手机号的 HMAC-SHA256 查找列',
  ADD COLUMN wechat_openid VARCHAR(64) NULL COMMENT '微信小程序 openid',
  ADD COLUMN wechat_unionid VARCHAR(64) NULL COMMENT '微信 unionid（可空）',
  ADD COLUMN real_name_status VARCHAR(16) NOT NULL DEFAULT 'UNVERIFIED'
    COMMENT 'UNVERIFIED / PENDING / VERIFIED / FAILED',
  ADD COLUMN real_name VARCHAR(255) NULL COMMENT '真实姓名（AES-256-GCM 密文）',
  ADD COLUMN real_name_masked VARCHAR(32) NULL COMMENT '脱敏姓名，如 陈**',
  ADD COLUMN id_card_no VARCHAR(255) NULL COMMENT '身份证号（AES-256-GCM 密文）',
  ADD COLUMN id_card_masked VARCHAR(32) NULL COMMENT '脱敏身份证号，如 4****1234',
  ADD COLUMN id_card_hash VARCHAR(64) NULL COMMENT '身份证号的 HMAC-SHA256 查找列',
  ADD COLUMN real_name_verified_at DATETIME NULL COMMENT '实名认证通过时间',
  ADD COLUMN real_name_pending_until DATETIME NULL COMMENT '演示环境异步核验的完成时间',
  ADD COLUMN real_name_attempts INT NOT NULL DEFAULT 0 COMMENT '已提交核验次数',
  ADD COLUMN real_name_reason VARCHAR(255) NULL COMMENT '认证失败原因（不含明文证件信息）';

ALTER TABLE users
  ADD UNIQUE KEY uk_users_phone_hash (phone_hash),
  ADD UNIQUE KEY uk_users_wechat_openid (wechat_openid),
  ADD UNIQUE KEY uk_users_id_card_hash (id_card_hash);

ALTER TABLE users
  ADD CONSTRAINT chk_users_real_name_status
  CHECK (real_name_status IN ('UNVERIFIED', 'PENDING', 'VERIFIED', 'FAILED'));

CREATE TABLE sms_verification_codes (
  id CHAR(36) PRIMARY KEY,
  phone_hash VARCHAR(64) NOT NULL,
  scene VARCHAR(24) NOT NULL,
  code_cipher VARCHAR(255) NOT NULL,
  user_id CHAR(36) NULL,
  expires_at DATETIME NOT NULL,
  consumed_at DATETIME NULL,
  attempts INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_sms_code_lookup (phone_hash, scene, created_at),
  INDEX idx_sms_code_expiry (expires_at)
) ENGINE=InnoDB COMMENT='短信验证码；只存密文，消费后标记，不物理删除以便审计';
