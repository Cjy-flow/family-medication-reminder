-- 当前用药档案：账号在界面上选中的那个档案，决定"现在以谁的档案在看提醒"。
--
-- 为什么放在 users 上，而不是另开会话表：
-- 这是账号级的选择，切换后应当跨刷新、跨设备保持。挂在会话上会变成"重登一次就回到默认档案"，
-- 而多份档案并行时，错误地把提醒呈现成别人的，是比多点一次更严重的问题。
--
-- 为什么带外键：避免出现指向已归档档案的悬空选择。档案的停用走的是 status='ARCHIVED'，
-- 不做物理删除，所以这条外键不会阻塞正常业务流程。
ALTER TABLE users ADD COLUMN current_profile_id CHAR(36) NULL AFTER status;

ALTER TABLE users ADD CONSTRAINT fk_users_current_profile
  FOREIGN KEY (current_profile_id) REFERENCES medication_profiles(id);
