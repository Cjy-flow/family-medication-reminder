-- 溯源问答的图片输入：图片独立成表，消息只挂 id 引用。
--
-- ai_messages.image_id 故意不加外键、对话删除与账号注销各自负责清理：
-- "删对话 → 删消息 → 清图片"的顺序如果被外键锁死，任何一步漏删都会让注销流程整体失败；
-- 用显式清理（见 AiConversationService.deleteConversations 与 AccountDeletionService），
-- 与 plan_imports 图片列的松散挂接方式保持一致。
CREATE TABLE ai_images (
  id CHAR(36) PRIMARY KEY,
  owner_id CHAR(36) NOT NULL,
  image_data MEDIUMBLOB NOT NULL,
  image_mime VARCHAR(32) NOT NULL,
  byte_size INT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_ai_image_owner FOREIGN KEY (owner_id) REFERENCES users(id)
) ENGINE=InnoDB;
CREATE INDEX idx_ai_image_owner ON ai_images(owner_id, created_at);

ALTER TABLE ai_messages ADD COLUMN image_id CHAR(36) NULL;
CREATE INDEX idx_ai_message_image ON ai_messages(image_id);
