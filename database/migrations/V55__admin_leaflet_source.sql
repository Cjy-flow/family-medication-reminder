-- 草稿尚未审核。保留现有版本和审核记录，标题兼作来源名称。
ALTER TABLE medicine_leaflets
  MODIFY COLUMN reviewed_by CHAR(36) NULL,
  MODIFY COLUMN published_at DATETIME(6) NULL;
