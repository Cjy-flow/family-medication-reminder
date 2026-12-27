-- 区分「账号到底有没有一份本人知道的密码」。
--
-- 背景：手机号验证码开户时 password_hash 里写的是一段随机 BCrypt（见 PhoneAccountService），
-- 目的是让密码登录永远匹配不上，而不是给用户一份密码。此前前端只能靠 phone_masked 是否为 null
-- 判断「能不能改密码」，这既把两件事混在一起，也堵死了「手机号账号后来想设密码」的路径。
--
-- 存量数据：
--   * 用户名注册 / 管理员创建 → 密码由本人或管理员设定，可登录 → 1
--   * 手机号开户 → 随机占位密码，不可登录 → 0
-- 历史版本没有「手机号账号设置密码」的入口，因此按 phone_hash 是否存在判定不会误伤。
ALTER TABLE users
  ADD COLUMN password_set TINYINT(1) NOT NULL DEFAULT 1 AFTER password_hash;

UPDATE users SET password_set = 0 WHERE phone_hash IS NOT NULL;
