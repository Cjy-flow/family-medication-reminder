package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 管理后台的数据访问层：安全告警、医疗机构、审计日志。
 *
 * 这里的写操作只有两类，都处在权限边界上：处置告警、创建机构。
 * 其余管理侧写入（审核资质、复核证明）会落在各自模块的 repository 里，
 * 不在这里堆成"管理员什么都能写"的大杂烩——那正是越权最容易发生的地方。
 */
@Repository
public class AdminRepository {

    /** 统一的时间下发格式：不带时区、秒级，与前端 formatDateTime 的解析方式一致 */
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /**
     * 告警的公共查询片段。
     *
     * 拆成常量供"列表"与"单条"共用：两个方法各写一遍 JOIN，
     * 早晚会出现列表能显示档案名、详情却是空白的偏差，而两边字段看起来还一模一样。
     * 三个目标全部走 LEFT JOIN——触发用户、档案、药品都可能为空
     * （系统自动触发、或药品与档案已被清理），内连接会让这些告警整条消失。
     */
    private static final String ALARM_SELECT = """
        SELECT a.id, a.alarm_type, a.risk_level, a.status, a.restriction_active, a.triggered_at, a.request_summary,
               tu.display_name AS trigger_user_name,
               p.display_name  AS target_profile_name,
               m.display_name  AS target_medicine_name
        FROM security_alarms a
        LEFT JOIN users tu ON tu.id = a.trigger_user_id
        LEFT JOIN medication_profiles p ON p.id = a.target_profile_id
        LEFT JOIN medicines m ON m.id = a.target_medicine_id
        """;

    private final JdbcTemplate jdbc;

    public AdminRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AlarmRow(
        String id, String alarmType, String riskLevel,
        String triggerUserName, String targetProfileName, String targetMedicineName,
        String requestSummaryJson, String status, boolean restrictionActive, String triggeredAt) { }

    public record AlarmActionRow(
        String id, String alarmId, String action, String operatorName, String resultNote, String createdAt) { }

    public record InstitutionRow(
        String id, String name, String institutionCode, String status, String createdAt) { }

    /**
     * 用户清单行。
     *
     * roleCodes 是 GROUP_CONCAT 出来的逗号串（按代码排序），在服务层拆成列表：
     */
    public record UserRow(
        String id, String username, String displayName, String status,
        String roleCodes, boolean mustChangePassword, String createdAt, boolean testAccount) { }

    public record AuditRow(
        String id, String operatorName, String operatorRole, String action, String targetType,
        String targetName, String result, String detail, String requestId, String ip, String createdAt) { }

    /* ---------------------------------- 告警 ---------------------------------- */

    public List<AlarmRow> findAlarms(String status, String riskLevel) {
        StringBuilder sql = new StringBuilder(ALARM_SELECT).append(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            sql.append(" AND a.status = ?");
            args.add(status);
        }
        if (riskLevel != null) {
            sql.append(" AND a.risk_level = ?");
            args.add(riskLevel);
        }
        sql.append(" ORDER BY a.triggered_at DESC");
        return jdbc.query(sql.toString(), ALARM_MAPPER, args.toArray());
    }

    public Optional<AlarmRow> findAlarmById(String id) {
        return jdbc.query(ALARM_SELECT + " WHERE a.id = ?", ALARM_MAPPER, id).stream().findFirst();
    }

    /**
     * 一次取回多条告警的处置记录。
     *
     * 逐条去查就是 N+1：列表一页 20 条告警 = 20 次额外查询，
     * 而每次查询都只是取几条处置说明。
     */
    public Map<String, List<AlarmActionRow>> findActionsByAlarmIds(List<String> alarmIds) {
        if (alarmIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(alarmIds.size(), "?"));
        List<AlarmActionRow> rows = jdbc.query("""
            SELECT aa.id, aa.alarm_id, aa.action, aa.result_note, aa.created_at,
                   u.display_name AS operator_name
            FROM alarm_actions aa
            LEFT JOIN users u ON u.id = aa.operator_id
            WHERE aa.alarm_id IN (%s)
            ORDER BY aa.created_at
            """.formatted(placeholders), ACTION_MAPPER, alarmIds.toArray());

        Map<String, List<AlarmActionRow>> grouped = new LinkedHashMap<>();
        for (AlarmActionRow row : rows) {
            grouped.computeIfAbsent(row.alarmId(), key -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    /**
     * 条件更新告警状态与限制开关。
     *
     * WHERE 里带上读取时的状态，是为了处理两个管理员同时处置同一条告警的情形：
     * 先读后写（读 → 判断 → 更新）在并发下会让后一次处置覆盖前一次，
     * 而两次处置的说明都写进了 alarm_actions ——
     * 表现是"处置记录有两条、状态却只反映其中一条"，事后完全看不出哪条生效。
     * 返回 0 行即表明期间被人改过，由服务层报冲突。
     *
     * 这里依赖驱动的默认行为（JDBC URL 上没有 useAffectedRows）：
     * Connector/J 默认在连接上打开 CLIENT_FOUND_ROWS，返回的是"匹配到"而不是"真正改动"的行数。
     * 对「解除限制」这一步这是必需的——它只关限制、不改状态，
     * 本身就是一次不改动任何值的更新；若哪天在 JDBC URL 上加了 useAffectedRows=true，
     * 这里的 0 行会被误判成并发冲突，表现是「解除限制点了没反应」。
     */
    public int updateAlarmState(String id, String expectedStatus, String nextStatus, boolean restrictionActive) {
        return jdbc.update("""
            UPDATE security_alarms SET status = ?, restriction_active = ?
            WHERE id = ? AND status = ?
            """, nextStatus, restrictionActive, id, expectedStatus);
    }

    public void insertAlarmAction(String alarmId, String operatorId, String action, String resultNote) {
        jdbc.update("""
            INSERT INTO alarm_actions (id, alarm_id, operator_id, action, result_note, created_at)
            VALUES (?,?,?,?,?,NOW())
            """, java.util.UUID.randomUUID().toString(), alarmId, operatorId, action, resultNote);
    }

    /* --------------------------------- 医疗机构 -------------------------------- */

    /** 按创建先后返回，与演示实现一致；管理页的搜索是客户端过滤，顺序变化会让用户以为数据丢了 */
    public List<InstitutionRow> findInstitutions() {
        return jdbc.query("""
            SELECT id, name, institution_code, status, created_at
            FROM medical_institutions
            ORDER BY created_at
            """, INSTITUTION_MAPPER);
    }

    public Optional<InstitutionRow> findInstitutionById(String id) {
        return jdbc.query("""
            SELECT id, name, institution_code, status, created_at
            FROM medical_institutions WHERE id = ?
            """, INSTITUTION_MAPPER, id).stream().findFirst();
    }

    public boolean existsInstitutionCode(String institutionCode) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM medical_institutions WHERE institution_code = ?", Integer.class, institutionCode);
        return count != null && count > 0;
    }
    public void setInstitutionType(String id, String type) {
        jdbc.update("UPDATE medical_institutions SET institution_type=? WHERE id=?", type, id);
    }

    public void insertInstitution(String id, String name, String institutionCode, String createdBy) {
        // status 不传，交给建表默认值 'ACTIVE'：默认值只有一处定义，避免这里写死一个将来会漂开的字面量
        jdbc.update("""
            INSERT INTO medical_institutions (id, name, institution_code, created_by, created_at, updated_at)
            VALUES (?,?,?,?,NOW(),NOW())
            """, id, name, institutionCode, createdBy);
    }

    /* -------------------------------- 用户清单 -------------------------------- */

    /**
     * 用户清单的公共列。
     *
     * 角色用 GROUP_CONCAT 一次查完，而不是"先查用户、再逐个查角色"：
     * 后者在用户数上就是 N+1 次查询，管理页一打开就是一屏请求。
     * LEFT JOIN 是必须的——没有任何角色的账号也要出现在清单里，
     * 否则管理员会以为"这个人不存在"。
     */
    private static final String USER_SELECT = """
        SELECT u.id, u.username, u.display_name, CASE WHEN u.closed_at IS NOT NULL THEN 'CLOSED' ELSE u.status END AS status, u.must_change_password, u.created_at, u.is_test_account,
               GROUP_CONCAT(r.code ORDER BY r.code) AS role_codes
        FROM users u
        LEFT JOIN user_roles ur ON ur.user_id = u.id
        LEFT JOIN roles r ON r.code = ur.role_code
        """;

    /** 与 USER_SELECT 里的聚合配套；ONLY_FULL_GROUP_BY 下漏一列就会直接报错 */
    private static final String USER_GROUP_BY =
        " GROUP BY u.id, u.username, u.display_name, u.status, u.closed_at, u.must_change_password, u.created_at, u.is_test_account ";

    /** 按注册先后返回。管理页的搜索是客户端过滤，顺序一乱就像数据丢了 */
    public List<UserRow> findUsers() {
        return jdbc.query(USER_SELECT + USER_GROUP_BY + "ORDER BY u.created_at", USER_MAPPER);
    }

    public Optional<UserRow> findUserById(String id) {
        return jdbc.query(USER_SELECT + " WHERE u.id = ? " + USER_GROUP_BY, USER_MAPPER, id).stream().findFirst();
    }

    /**
     * 重置密码：换哈希，并标记"必须先改密"。
     *
     * 两列一起写，和 UserRepository.resetPassword 是同一条语义；
     * 这里用 JdbcTemplate 是因为 AdminService 整体走这一层，
     * 混用 JPA 的批量更新会让"这次到底写了哪几列"在不同模块里说法不一。
     */
    public int resetPassword(String userId, String passwordHash) {
        return jdbc.update("""
            UPDATE users SET password_hash = ?, must_change_password = TRUE, session_version = session_version + 1, updated_at = NOW()
            WHERE id = ? AND closed_at IS NULL
            """, passwordHash, userId);
    }

    /* --------------------------------- 审计日志 -------------------------------- */

    public int setTestPassword(String userId, String passwordHash) {
        return jdbc.update("""
            UPDATE users SET password_hash = ?, must_change_password = FALSE,
              session_version = session_version + 1, updated_at = NOW()
            WHERE id = ? AND is_test_account = TRUE AND closed_at IS NULL AND status = 'ACTIVE'
            """, passwordHash, userId);
    }

    public long countAuditLogs(String action, String result, String keyword) {
        List<Object> args = new ArrayList<>();
        String where = auditWhere(action, result, keyword, args);
        Long total = jdbc.queryForObject(
            "SELECT COUNT(*) FROM audit_logs l LEFT JOIN users u ON u.id = l.actor_id" + where,
            Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<AuditRow> findAuditLogs(String action, String result, String keyword, int limit, int offset) {
        List<Object> args = new ArrayList<>();
        String where = auditWhere(action, result, keyword, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("""
            SELECT l.id, l.actor_role, l.action, l.resource_type, l.request_id, l.result, l.created_at,
                   u.display_name AS operator_name,
                   JSON_UNQUOTE(JSON_EXTRACT(l.summary, '$.targetName')) AS target_name,
                   JSON_UNQUOTE(JSON_EXTRACT(l.summary, '$.detail'))     AS detail,
                   JSON_UNQUOTE(JSON_EXTRACT(l.summary, '$.ip'))         AS ip
            FROM audit_logs l
            LEFT JOIN users u ON u.id = l.actor_id
            """ + where + " ORDER BY l.created_at DESC LIMIT ? OFFSET ?", AUDIT_MAPPER, args.toArray());
    }

    /**
     * 筛选条件构造。查询与计数共用同一份 WHERE——
     * 两处各写一遍，早晚会出现"总条数是 37、翻到第 3 页却是空的"这类问题。
     */
    private String auditWhere(String action, String result, String keyword, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (action != null) {
            where.append(" AND l.action = ?");
            args.add(action);
        }
        if (result != null) {
            where.append(" AND l.result = ?");
            args.add(result);
        }
        if (keyword != null) {
            // targetName 与 detail 存在 summary 里（由各业务模块按自己语境写入，键名不保证齐全），
            // 所以直接在 summary 原文上匹配：比拆开 JSON 再比更稳，也不会因某个模块少写一个键就搜不到。
            String like = "%" + escapeLike(keyword) + "%";
            // 老版本 AI 审计包含问题正文，不能通过关键词搜索及计数探测聊天内容。
            where.append(" AND (u.display_name LIKE ? OR l.request_id LIKE ? OR (l.action <> 'AI_ASK' AND l.summary LIKE ?))");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        return where.toString();
    }

    /**
     * 转义 LIKE 通配符。
     *
     * 不转义时，管理员在关键字里打一个 % 就会匹配出全部日志——
     * 界面上看起来像"筛选没生效"，而实际是搜索框把输入当成了通配符。
     */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }


    /* ---------------------------------- 映射 ---------------------------------- */

    private static final RowMapper<AlarmRow> ALARM_MAPPER = (rs, rowNum) -> new AlarmRow(
        rs.getString("id"),
        rs.getString("alarm_type"),
        rs.getString("risk_level"),
        rs.getString("trigger_user_name"),
        rs.getString("target_profile_name"),
        rs.getString("target_medicine_name"),
        rs.getString("request_summary"),
        rs.getString("status"),
        rs.getBoolean("restriction_active"),
        iso(rs.getTimestamp("triggered_at")));

    private static final RowMapper<AlarmActionRow> ACTION_MAPPER = (rs, rowNum) -> new AlarmActionRow(
        rs.getString("id"),
        rs.getString("alarm_id"),
        rs.getString("action"),
        rs.getString("operator_name"),
        rs.getString("result_note"),
        iso(rs.getTimestamp("created_at")));

    private static final RowMapper<InstitutionRow> INSTITUTION_MAPPER = (rs, rowNum) -> new InstitutionRow(
        rs.getString("id"),
        rs.getString("name"),
        rs.getString("institution_code"),
        rs.getString("status"),
        iso(rs.getTimestamp("created_at")));

    private static final RowMapper<UserRow> USER_MAPPER = (rs, rowNum) -> new UserRow(
        rs.getString("id"),
        rs.getString("username"),
        rs.getString("display_name"),
        rs.getString("status"),
        rs.getString("role_codes"),
        rs.getBoolean("must_change_password"),
        iso(rs.getTimestamp("created_at")), rs.getBoolean("is_test_account"));

    private static final RowMapper<AuditRow> AUDIT_MAPPER = (rs, rowNum) -> new AuditRow(
        rs.getString("id"),
        rs.getString("operator_name"),
        rs.getString("actor_role"),
        rs.getString("action"),
        rs.getString("resource_type"),
        rs.getString("target_name"),
        rs.getString("result"),
        rs.getString("detail"),
        rs.getString("request_id"),
        rs.getString("ip"),
        iso(rs.getTimestamp("created_at")));


    private static String iso(Timestamp timestamp) {
        if (timestamp == null) return null;
        LocalDateTime value = timestamp.toLocalDateTime();
        return value.format(ISO);
    }
}
