-- V36：敏感字段加密后的容量余量
--
-- dosage_text 现在以 AES-256-GCM 密文存储（v1: 前缀 + Base64），
-- 字符串长度约为明文的 4/3。原 VARCHAR(200) 只能容纳约 145 字的明文，
-- 超长剂量文本会在写入时报错；这里扩到 VARCHAR(500)，保留足够余量。
-- plan_imports.original_text 已是 MEDIUMTEXT，无需调整。
ALTER TABLE medication_plans
  MODIFY COLUMN dosage_text VARCHAR(500) NULL;
