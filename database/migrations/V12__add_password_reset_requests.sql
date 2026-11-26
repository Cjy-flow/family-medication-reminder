-- 忘记密码申请：登录页提交，管理员在后台重置
--
-- 为什么单独建表，而不是在 users 上加一列"申请中"：
-- 申请是一次有时间的动作（谁、什么时候、说了什么、谁处理的），
-- 这些要能被追溯。users 上的一列布尔值只能表示"现在有没有申请"，
-- 管理员点完就再也说不清"这个人上周到底申请过没有"。
--
-- user_id 不存"用户填的用户名"：用户名可能被改，也可能根本不存在。
-- 只存解析出来的账号 id，查不到就不落库——避免这张表变成任意人可写的公告板。
--
-- status：
--   PENDING    待处理（同一个人同时只保留一条，见 PasswordResetRequestRepository）
--   HANDLED    管理员已重置密码，或本人自己想起来密码改掉了
--   DISMISSED  管理员判定为无效申请（输错账号、重复捣乱等）

CREATE TABLE password_reset_requests (
  id           VARCHAR(36) NOT NULL,
  user_id      VARCHAR(36) NOT NULL,
  note         VARCHAR(200) NULL,
  status       VARCHAR(16) NOT NULL,
  requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  handled_by   VARCHAR(36) NULL,
  handled_at   DATETIME NULL,
  PRIMARY KEY (id),
  KEY idx_prr_user_status (user_id, status),
  KEY idx_prr_status_time (status, requested_at),
  CONSTRAINT fk_prr_user FOREIGN KEY (user_id) REFERENCES users (id),
  CONSTRAINT fk_prr_handler FOREIGN KEY (handled_by) REFERENCES users (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
