-- 头像支持自由上传图片
--
-- V9 里 avatar 只有 32 字符，装得下预置编号（a1）但装不下载荷地址。
-- 上传后的头像存的是站内相对路径（/api/v1/avatars/<uuid>.jpg，约 55 字符），
-- 预留到 255 是为了以后换存储方案（如带 CDN 域名的绝对地址）不用再改表结构。
--
-- 仍然只存路径、不存图片本体：图片落在磁盘目录（app.upload.avatar-dir），
-- 数据库里塞 BLOB 会让每次查账号资料都把几万个字节读进内存，
-- 而头像在 /me、登录响应里都会被顺带查出来。
--
-- 取值语义保持三种：
--   NULL       没选过，前端回退"昵称首字"
--   a1..a8     预置头像编号
--   /api/v1/avatars/...  上传的图片

ALTER TABLE users
  MODIFY COLUMN avatar VARCHAR(255) NULL;
