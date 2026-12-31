package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 站内消息的数据访问层。
 *
 * 删除仅设置个人消息的隐藏时间，不影响其来源业务。所有收件箱查询和读写统一排除已删除消息。
 */
@Repository
public class NotificationRepository {

    /** 与前端 formatDateTime 相同的解析口径：不带时区、秒级 */
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** 一个人一次最多看这么多条：再多也不会往下翻，只会把首屏拖慢 */
    private static final int PAGE_LIMIT = 200;

    private final JdbcTemplate jdbc;

    public NotificationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record NotificationRow(
        String id, String category, String title, String body, String link,
        boolean read, String createdAt) { }

    private static final RowMapper<NotificationRow> MAPPER = (rs, rowNum) -> new NotificationRow(
        rs.getString("id"),
        rs.getString("category"),
        rs.getString("title"),
        rs.getString("body"),
        rs.getString("link"),
        rs.getTimestamp("read_at") != null,
        iso(rs.getTimestamp("created_at")));

    public void insert(String userId, String category, String title, String body, String link) {
        jdbc.update("""
            INSERT INTO user_notifications (id, user_id, category, title, body, link, created_at)
            VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP)
            """, UUID.randomUUID().toString(), userId, category, title, body, link);
    }

    public List<NotificationRow> findByUser(String userId) {
        return jdbc.query("""
            SELECT id, category, title, body, link, read_at, created_at
              FROM user_notifications
             WHERE user_id = ? AND deleted_at IS NULL
             ORDER BY created_at DESC, id DESC
             LIMIT ?
            """, MAPPER, userId, PAGE_LIMIT);
    }

    public int unreadCount(String userId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_notifications WHERE user_id = ? AND deleted_at IS NULL AND read_at IS NULL",
            Integer.class, userId);
        return count == null ? 0 : count;
    }

    /** 带上 user_id：按 id 直接改会把别人的消息标成已读 */
    public int markRead(String userId, String id) {
        return jdbc.update(
            "UPDATE user_notifications SET read_at = CURRENT_TIMESTAMP WHERE id = ? AND user_id = ? AND deleted_at IS NULL AND read_at IS NULL",
            id, userId);
    }

    public int markAllRead(String userId) {
        return jdbc.update(
            "UPDATE user_notifications SET read_at = CURRENT_TIMESTAMP WHERE user_id = ? AND deleted_at IS NULL AND read_at IS NULL",
            userId);
    }

    /** 批量标为已读：空集合直接跳过，避免拼出非法 IN () SQL */
    public int markReadBatch(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(ids);
        return jdbc.update(
            "UPDATE user_notifications SET read_at = CURRENT_TIMESTAMP WHERE user_id = ? AND deleted_at IS NULL AND read_at IS NULL AND id IN ("
                + placeholders(ids.size()) + ")",
            args.toArray());
    }

    /** 批量标为未读：同样带 user_id，不能动别人的消息 */
    public int markUnreadBatch(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(ids);
        return jdbc.update(
            "UPDATE user_notifications SET read_at = NULL WHERE user_id = ? AND deleted_at IS NULL AND read_at IS NOT NULL AND id IN ("
                + placeholders(ids.size()) + ")",
            args.toArray());
    }

    public void hideBatch(String userId, List<String> ids) {
        if (ids.isEmpty()) return;
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(ids);
        jdbc.update("UPDATE user_notifications SET deleted_at = CURRENT_TIMESTAMP "
            + "WHERE user_id = ? AND deleted_at IS NULL AND id IN (" + placeholders(ids.size()) + ")",
            args.toArray());
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static String iso(Timestamp value) {
        return value == null ? null : value.toLocalDateTime().format(ISO);
    }
}
