-- 注销保留历史业务关联，永久停用账号并记录注销时间。
ALTER TABLE users ADD COLUMN closed_at DATETIME NULL;
