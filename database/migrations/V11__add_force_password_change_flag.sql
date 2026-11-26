-- 管理员重置密码后，强制用户下次登录先改密
--
-- 为什么需要单独一列，而不是"密码等于初始密码就要求改"：
-- 后者要靠比对明文或哈希，等于把临时密码的判断散在每次请求里，
-- 而且用户如果恰好把密码设成同一个初始密码，这个判断会一直成立。
-- 一个显式的开关，语义只有一句：这个账号的密码是管理员代设的，还没被本人换掉。
--
-- 默认 FALSE（存量账号不受影响）。管理员重置时置 TRUE，
-- 用户自己改完密码后由 AuthService.changePassword 置回 FALSE。

ALTER TABLE users
  ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
