-- 医生角色下线。
--
-- 客户端分工调整为：
--   微信小程序 —— 普通用户与家属的全部功能（档案、提醒、记录、计划码、问答、照护授权）
--   Web 端     —— 仅管理员后台（用户管理、安全告警、审计日志）
--
-- 因此 DOCTOR 不再是系统内的有效角色：
--   1. 撤销所有账号上的医生角色授予，避免历史账号继续带着医生权限登录；
--   2. 删除 roles 里的 DOCTOR 定义，让权限判断无从命中。
--
-- doctor_profiles / prescriptions / doctor_plan_invitations 等表保留：
-- 它们记录了历史业务数据，直接 DROP 会连带删除审计线索与外键依赖，
-- 但代码层已不再暴露任何医生入口，这些表只作为历史留档存在。
--
-- GUARDIAN（家属）是"普通账号 + 细粒度照护授权"的身份标识，
-- 真正的数据边界仍由 family_relations 的授权项决定。

DELETE FROM user_roles WHERE role_code IN ('DOCTOR', 'REVIEW_DOCTOR');
DELETE FROM roles WHERE code IN ('DOCTOR', 'REVIEW_DOCTOR');

INSERT IGNORE INTO roles (code, name) VALUES ('GUARDIAN', '家属');
