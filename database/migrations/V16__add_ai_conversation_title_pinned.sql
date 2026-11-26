-- 历史对话支持自定义名称与置顶。
-- title 为空时列表仍回退到「第一条用户提问」；pinned_at 非空表示置顶，
-- 取消置顶只需置空，不丢原始创建时间。
ALTER TABLE ai_conversations
  ADD COLUMN title VARCHAR(60) NULL AFTER profile_id,
  ADD COLUMN pinned_at DATETIME NULL AFTER status;
