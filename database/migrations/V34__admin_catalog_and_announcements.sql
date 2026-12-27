-- V34：管理后台职责补齐（药品目录字段、站点公告、问答复核留痕）
--
-- 1) 药品目录补四个"给管理员维护、给普通用户展示"的字段。
--    规格/批号/适用人群/有效期都是可选资料：扫码或目录页拿不到时按空显示，
--    所以四列一律允许 NULL，不回填假数据。MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS，
--    这里按普通 ADD 书写；Flyway 保证本迁移只执行一次，无需幂等判断。
ALTER TABLE medicines
  ADD COLUMN spec VARCHAR(120) NULL,
  ADD COLUMN batch_no VARCHAR(64) NULL,
  ADD COLUMN applicable_population VARCHAR(200) NULL,
  ADD COLUMN expiry_date DATE NULL;

-- 2) 站点公告。管理员发布、下架，内容对全体登录用户可见。
--    status 默认 PUBLISHED：管理端"新建即发布"是唯一入口，草稿只是保留字段，
--    避免发布动作还要多一次状态切换。
CREATE TABLE announcements (
  id CHAR(36) PRIMARY KEY,
  title VARCHAR(200) NOT NULL,
  content TEXT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
  published_by CHAR(36) NULL,
  published_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  CONSTRAINT fk_announcement_publisher FOREIGN KEY (published_by) REFERENCES users(id),
  CONSTRAINT chk_announcement_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'OFFLINE'))
) ENGINE=InnoDB COMMENT='管理端站点公告，按发布时间倒序展示';

-- 3) 问答复核。默认 PENDING：新产生的对话必须显式复核后才能标记为"已看过"，
--    FLAGGED 用于标记需要跟进的可疑问答。reviewed_by 不建外键：审核人账号可能被注销，
--    留痕要能独立于账号存活（与 audit_logs.actor_id 的可空设计同一取向）。
ALTER TABLE ai_conversations
  ADD COLUMN review_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  ADD COLUMN reviewed_by CHAR(36) NULL,
  ADD COLUMN reviewed_at DATETIME NULL,
  ADD COLUMN review_note VARCHAR(500) NULL,
  ADD CONSTRAINT chk_ai_conversation_review_status CHECK (review_status IN ('PENDING', 'REVIEWED', 'FLAGGED'));
