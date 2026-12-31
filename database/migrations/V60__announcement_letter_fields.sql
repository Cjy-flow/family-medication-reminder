-- V60：站点公告改为书信格式（称呼 + 正文 + 落款署名）
-- 管理端与用户端共用同一套字段与排版，保证两端所见一致。
-- 两列均可空：旧公告不强行回填，空称呼/空署名时前端按降级排版处理。
ALTER TABLE announcements
  ADD COLUMN salutation VARCHAR(200) NULL,
  ADD COLUMN signature VARCHAR(200) NULL;
