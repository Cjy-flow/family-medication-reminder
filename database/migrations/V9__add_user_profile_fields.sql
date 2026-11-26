-- 账号个人资料：头像与性别
--
-- 头像不存图片：本项目没有对象存储，也没有文件上传通道，为一张头像去架一套
-- 上传/裁剪/清理流程不划算。这里存的是前端预置头像的编号（如 a1），
-- 由前端映射成「emoji + 渐变底」渲染。
-- 允许为 NULL：表示用户没选过，前端回退到"昵称首字"那个默认头像。
--
-- 性别只用于资料展示，不参与任何用药判断，所以取值收敛为四个，
-- 并且给"不想说"留了 UNSPECIFIED 这个默认值——默认值必须是它，
-- 不能默认成 MALE/FEMALE，否则等于替用户做了选择。

ALTER TABLE users
  ADD COLUMN avatar VARCHAR(32) NULL AFTER display_name,
  ADD COLUMN gender VARCHAR(16) NOT NULL DEFAULT 'UNSPECIFIED' AFTER avatar;

ALTER TABLE users
  ADD CONSTRAINT chk_users_gender CHECK (gender IN ('MALE', 'FEMALE', 'OTHER', 'UNSPECIFIED'));
