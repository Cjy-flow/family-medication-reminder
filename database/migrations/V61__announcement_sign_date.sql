-- V61：公告书信落款增加可选的「落款日期」（纯文本，如"2026年12月30日"）。
-- 留空时两端降级用发布日期展示，保证落款始终有日期、且与发布记录一致。
ALTER TABLE announcements
  ADD COLUMN sign_date VARCHAR(100) NULL;
