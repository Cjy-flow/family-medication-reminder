-- ============================================================================
-- 家庭用药提醒系统 · V18 站内消息
--
-- 用途：把"审核通过了""邀请被接受了"这类需要告知本人的事件留在站内一份，
-- 用户不必靠反复刷新页面去猜结果。它不是聊天，也不是推送通道：
-- 只有服务端在业务动作发生时写入，用户侧只能读与标记已读。
--
-- 为什么不复用 audit_logs：
-- 审计是给管理员追责用的，字段里没有"这条给谁看"，也没有已读状态；
-- 把审计当消息下发，等于把管理侧的操作明细暴露给被操作的人。
--
-- category 目前的取值：
--   DOCTOR_REVIEW   医生资质审核结果
--   SPECIAL_PROOF   特殊药品证明复核结果
--   FAMILY          家庭邀请与照护关系
--   SYSTEM          预留给后续的系统通知（本版不产生）
--
-- link 是站内路径（如 /doctor/profile），前端点击整条消息时据此跳转。
-- 存路径而不是页面名：页面名是前端实现细节，改名后服务端不必跟着迁移。
-- ============================================================================

CREATE TABLE user_notifications (
  id         VARCHAR(36)  NOT NULL,
  user_id    VARCHAR(36)  NOT NULL,
  category   VARCHAR(32)  NOT NULL,
  title      VARCHAR(120) NOT NULL,
  body       VARCHAR(1000) NULL,
  link       VARCHAR(200) NULL,
  read_at    DATETIME     NULL,
  created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  -- 未读数与"最近消息"都按 (user_id, created_at) 走，索引带上 read_at 让未读统计不必回表
  KEY idx_notification_user_time (user_id, created_at),
  KEY idx_notification_user_unread (user_id, read_at),
  CONSTRAINT fk_notification_user FOREIGN KEY (user_id) REFERENCES users (id),
  CONSTRAINT chk_notification_category CHECK (category IN ('DOCTOR_REVIEW', 'SPECIAL_PROOF', 'FAMILY', 'SYSTEM'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
