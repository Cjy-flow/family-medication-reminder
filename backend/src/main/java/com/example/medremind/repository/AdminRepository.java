package com.example.medremind.repository;

import com.example.medremind.domain.SystemActor;
import com.example.medremind.dto.AdminDtos;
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
 * 管理后台的数据访问层：安全告警、用户清单、审计日志。
 *
 * 这里的写操作只有一处，处在权限边界上：处置告警。
 * 其余管理侧写入（如重置密码）由各自模块负责，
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
        // 系统自动记录账号不是可管理的人，不出现在管理页清单里
        return jdbc.query(USER_SELECT + " WHERE u.id <> '" + SystemActor.USER_ID + "' "
            + USER_GROUP_BY + "ORDER BY u.created_at", USER_MAPPER);
    }

    public Optional<UserRow> findUserById(String id) {
        return jdbc.query(USER_SELECT + " WHERE u.id = ? " + USER_GROUP_BY, USER_MAPPER, id).stream().findFirst();
    }

    /**
     * 重置密码：换哈希，并标记"必须先改密"。
     *
     * 和 UserRepository.resetPassword 一样，同时标记账号已持有临时密码。
     * 这里用 JdbcTemplate 是因为 AdminService 整体走这一层，
     * 混用 JPA 的批量更新会让"这次到底写了哪几列"在不同模块里说法不一。
     */
    public int resetPassword(String userId, String passwordHash) {
        return jdbc.update("""
            UPDATE users SET password_hash = ?, password_set = TRUE, must_change_password = TRUE,
              session_version = session_version + 1, updated_at = NOW()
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

    /* ============================== 管理端目录维护 ============================== */

    public record MedicineAdminRow(String id, String name, String displayName,
                                   String tradeName, String dosageForm, String manufacturer,
                                   String approvalNumber, String categoryId,
                                   String categoryType, String categoryName, String barcode,
                                   String spec, String batchNo, String applicablePopulation,
                                   String expiryDate, int leafletCount, int publishedLeafletCount,
                                   String status) { }

    public record CategoryRow(String id, String name, String code, String categoryType,
                              int activeVersion, String status) { }

    public record InteractionAdminRow(String id, String drugA, String drugB, String risk,
                                      String summary, String advice, String sourceTitle,
                                      String sourceVersion, String status) { }

    public record AnnouncementRow(String id, String title, String content,
                                  String salutation, String signature, String signDate, String status,
                                  String publishedBy, String publishedAt,
                                  String createdAt, String updatedAt) { }

    public record AiConversationRow(String id, String userId, String userName, String profileId,
                                    String profileName, String title, String status,
                                    String reviewStatus, String reviewedBy, String reviewedAt,
                                    String reviewNote, String createdAt, int messageCount,
                                    String lastUserQuestion) { }

    public record AiMessageRow(String id, String role, String content, String refusalReason,
                               String imageId, String createdAt) { }

    /**
     * 管理端药品查询的公共列。
     *
     * 分类用 LEFT JOIN：历史上可能因清理而缺分类，此时条目仍要出现在管理页，
     * 否则管理员无法把坏数据修好。普通用户侧只查已发布药品，这里不过滤状态。
     */
    private static final String MEDICINE_ADMIN_SELECT = """
        SELECT m.id, m.generic_name AS name, m.display_name, m.trade_name, m.dosage_form,
               m.manufacturer, m.approval_number, m.category_id, m.barcode,
               m.spec, m.batch_no, m.applicable_population, m.expiry_date,
               (SELECT COUNT(*) FROM medicine_leaflets l WHERE l.medicine_id = m.id) AS leaflet_count,
               (SELECT COUNT(*) FROM medicine_leaflets l WHERE l.medicine_id = m.id AND l.status = 'PUBLISHED') AS published_leaflet_count,
               m.status,
               c.category_type, c.name AS category_name
          FROM medicines m
          LEFT JOIN medicine_categories c ON c.id = m.category_id
        """;

    private static final String INTERACTION_SELECT = """
        SELECT i.id, i.medicine_id AS drug_a, i.interacting_generic AS drug_b, i.risk_level AS risk,
               i.summary, i.advice, i.source_title, i.source_version, i.status
          FROM medicine_interactions i
        """;

    private static final String ANNOUNCEMENT_SELECT =
        "SELECT id, title, content, salutation, signature, sign_date, status, published_by, published_at, created_at, updated_at FROM announcements";

    private static final String AI_CONVERSATION_SELECT = """
        SELECT c.id, c.requester_id AS user_id, c.profile_id, c.title, c.status,
               c.review_status, c.reviewed_by, c.reviewed_at, c.review_note, c.created_at,
               u.display_name AS user_name, p.display_name AS profile_name,
               (SELECT COUNT(*) FROM ai_messages m WHERE m.conversation_id = c.id) AS message_count,
               (SELECT LEFT(m2.content, 40) FROM ai_messages m2
                 WHERE m2.conversation_id = c.id AND m2.role = 'USER'
                 ORDER BY m2.created_at, m2.id LIMIT 1) AS last_user_question
          FROM ai_conversations c
          LEFT JOIN users u ON u.id = c.requester_id
          LEFT JOIN medication_profiles p ON p.id = c.profile_id
        """;

    /* -------------------------------- 药品 -------------------------------- */

    public List<MedicineAdminRow> findAdminMedicines(String status, String keyword) {
        StringBuilder sql = new StringBuilder(MEDICINE_ADMIN_SELECT).append(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            sql.append(" AND m.status = ?");
            args.add(status);
        }
        if (keyword != null) {
            String like = "%" + escapeLike(keyword) + "%";
            sql.append(" AND (m.generic_name LIKE ? OR m.display_name LIKE ? OR m.trade_name LIKE ? "
                + "OR m.barcode LIKE ? OR m.spec LIKE ? OR m.manufacturer LIKE ? "
                + "OR m.approval_number LIKE ? OR m.dosage_form LIKE ? OR m.batch_no LIKE ?)");
            for (int k = 0; k < 9; k++) args.add(like);
        }
        sql.append(" ORDER BY m.display_name, m.id");
        return jdbc.query(sql.toString(), MEDICINE_ADMIN_MAPPER, args.toArray());
    }

    public Optional<MedicineAdminRow> findAdminMedicineById(String id) {
        return jdbc.query(MEDICINE_ADMIN_SELECT + " WHERE m.id = ?", MEDICINE_ADMIN_MAPPER, id)
            .stream().findFirst();
    }

    /** excludeId 用于编辑时排除自身；新建时传 null。 */
    public int countMedicinesByBarcode(String barcode, String excludeId) {
        if (excludeId == null) {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM medicines WHERE barcode = ?", Long.class, barcode);
            return n == null ? 0 : n.intValue();
        }
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM medicines WHERE barcode = ? AND id <> ?",
            Long.class, barcode, excludeId);
        return n == null ? 0 : n.intValue();
    }

    /**
     * 插入药品。created_at / updated_at 不在 INSERT 列里：线上两列都有 DEFAULT CURRENT_TIMESTAMP，
     * H2 测试库的 medicines 表也没有这两列， omit 才能在两边都跑通。
     */
    public void insertMedicine(String id, String name, String displayName, String tradeName,
                               String dosageForm, String manufacturer, String approvalNumber,
                               String categoryId, int categoryVersion,
                               String barcode, String spec, String batchNo, String applicablePopulation,
                               String expiryDate, String status, String operatorId) {
        jdbc.update("""
            INSERT INTO medicines (id, generic_name, display_name, trade_name, dosage_form, manufacturer,
                                   approval_number, category_id, category_version,
                                   barcode, spec, batch_no, applicable_population, expiry_date, status, created_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, id, name, displayName, tradeName, dosageForm, manufacturer, approvalNumber,
            categoryId, categoryVersion, barcode, spec, batchNo, applicablePopulation, expiryDate, status, operatorId);
    }

    /** updated_at 同上：线上由 ON UPDATE CURRENT_TIMESTAMP 自动维护，不在此显式赋值。 */
    public int updateMedicine(String id, String name, String displayName, String tradeName,
                              String dosageForm, String manufacturer, String approvalNumber,
                              String categoryId, int categoryVersion,
                              String barcode, String spec, String batchNo, String applicablePopulation,
                              String expiryDate) {
        return jdbc.update("""
            UPDATE medicines SET generic_name = ?, display_name = ?, trade_name = ?, dosage_form = ?,
                                 manufacturer = ?, approval_number = ?, category_id = ?, category_version = ?,
                                 barcode = ?, spec = ?, batch_no = ?, applicable_population = ?, expiry_date = ?
             WHERE id = ?
            """, name, displayName, tradeName, dosageForm, manufacturer, approvalNumber,
            categoryId, categoryVersion, barcode, spec, batchNo, applicablePopulation, expiryDate, id);
    }

    public int updateMedicineStatus(String id, String status) {
        return jdbc.update("UPDATE medicines SET status = ? WHERE id = ?", status, id);
    }

    /* -------------------------------- 分类 -------------------------------- */

    public List<CategoryRow> findCategories() {
        return jdbc.query("SELECT id, name, code, category_type, active_version, status "
            + "FROM medicine_categories ORDER BY name, id", CATEGORY_MAPPER);
    }

    public Optional<CategoryRow> findCategoryById(String id) {
        return jdbc.query("SELECT id, name, code, category_type, active_version, status "
            + "FROM medicine_categories WHERE id = ?", CATEGORY_MAPPER, id).stream().findFirst();
    }

    public int insertCategory(String id, String code, String name, String categoryType,
                              int activeVersion, String status, String operatorId) {
        return jdbc.update("""
            INSERT INTO medicine_categories (id, code, name, category_type, active_version, status, created_by)
            VALUES (?,?,?,?,?,?,?)
            """, id, code, name, categoryType, activeVersion, status, operatorId);
    }

    public int updateCategory(String id, String name, int activeVersion, String status) {
        return jdbc.update("UPDATE medicine_categories SET name = ?, active_version = ?, status = ? WHERE id = ?",
            name, activeVersion, status, id);
    }

    public int countCategoryVersion(String categoryId, int version) {
        Long n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM medicine_category_versions WHERE category_id = ? AND version_number = ?",
            Long.class, categoryId, version);
        return n == null ? 0 : n.intValue();
    }

    /** active_version 变化时写一条留痕；basis 是必填列，写清楚来源而不是塞空串。 */
    public void insertCategoryVersion(String id, String categoryId, int version, String operatorId) {
        jdbc.update("""
            INSERT INTO medicine_category_versions (id, category_id, version_number, basis, effective_from, created_by)
            VALUES (?,?,?,?,NOW(),?)
            """, id, categoryId, version, "管理员维护分类版本", operatorId);
    }

    /* ------------------------------ 相互作用 ------------------------------ */

    public List<InteractionAdminRow> findInteractions() {
        return jdbc.query(INTERACTION_SELECT + " ORDER BY i.source_title, i.id", INTERACTION_MAPPER);
    }

    public Optional<InteractionAdminRow> findInteractionById(String id) {
        return jdbc.query(INTERACTION_SELECT + " WHERE i.id = ?", INTERACTION_MAPPER, id)
            .stream().findFirst();
    }

    /**
     * drugA 既接受药品 id，也接受通用名/展示名：管理端录入时手边未必有 id，
     * 但库里 medicine_id 是外键，必须先解析成真实 id 才能落库。
     */
    public String resolveMedicineId(String drug) {
        List<String> byId = jdbc.queryForList("SELECT id FROM medicines WHERE id = ?", String.class, drug);
        if (!byId.isEmpty()) return byId.get(0);
        List<String> byName = jdbc.queryForList(
            "SELECT id FROM medicines WHERE generic_name = ? OR display_name = ? ORDER BY id LIMIT 1",
            String.class, drug, drug);
        return byName.isEmpty() ? null : byName.get(0);
    }

    public void insertInteraction(String id, String medicineId, String interactingGeneric, String risk,
                                  String summary, String advice, String sourceTitle, String sourceVersion,
                                  String status) {
        jdbc.update("""
            INSERT INTO medicine_interactions
              (id, medicine_id, interacting_generic, risk_level, summary, advice, source_title, source_version, status, created_at)
            VALUES (?,?,?,?,?,?,?,?,?,NOW())
            """, id, medicineId, interactingGeneric, risk, summary, advice, sourceTitle, sourceVersion, status);
    }

    public int updateInteraction(String id, String medicineId, String interactingGeneric, String risk,
                                 String summary, String advice, String sourceTitle, String sourceVersion) {
        return jdbc.update("""
            UPDATE medicine_interactions SET medicine_id = ?, interacting_generic = ?, risk_level = ?,
                                             summary = ?, advice = ?, source_title = ?, source_version = ?
             WHERE id = ?
            """, medicineId, interactingGeneric, risk, summary, advice, sourceTitle, sourceVersion, id);
    }

    public int updateInteractionStatus(String id, String status) {
        return jdbc.update("UPDATE medicine_interactions SET status = ? WHERE id = ?", status, id);
    }

    /* -------------------------------- 公告 -------------------------------- */

    public List<AnnouncementRow> findAnnouncements() {
        return jdbc.query(ANNOUNCEMENT_SELECT + " ORDER BY created_at DESC, id", ANNOUNCEMENT_MAPPER);
    }

    public Optional<AnnouncementRow> findAnnouncementById(String id) {
        return jdbc.query(ANNOUNCEMENT_SELECT + " WHERE id = ?", ANNOUNCEMENT_MAPPER, id)
            .stream().findFirst();
    }

    public void insertAnnouncement(String id, String title, String salutation, String content, String signature, String signDate,
                                   String operatorId, java.time.LocalDateTime publishedAt) {
        jdbc.update("""
            INSERT INTO announcements (id, title, content, salutation, signature, sign_date, status, published_by, published_at, created_at, updated_at)
            VALUES (?,?,?,?,?,?,'PUBLISHED',?,COALESCE(?,CURRENT_TIMESTAMP),NOW(),NOW())
            """, id, title, content, salutation, signature, signDate, operatorId, publishedAt);
    }

    /** 编辑并重新发布：更新正文与落款，重新置为 PUBLISHED 并刷新发布时间（替换旧的已发布版本）。 */
    public int updateAnnouncement(String id, String title, String salutation, String content, String signature, String signDate,
                                  String operatorId, java.time.LocalDateTime publishedAt) {
        return jdbc.update("""
            UPDATE announcements
               SET title = ?, content = ?, salutation = ?, signature = ?, sign_date = ?, status = 'PUBLISHED',
                   published_by = ?, published_at = COALESCE(?, CURRENT_TIMESTAMP), updated_at = NOW()
             WHERE id = ?
            """, title, content, salutation, signature, signDate, operatorId, publishedAt, id);
    }

    public int offlineAnnouncement(String id) {
        return jdbc.update("UPDATE announcements SET status = 'OFFLINE', updated_at = NOW() WHERE id = ?", id);
    }

    /* ------------------------------ 问答审核 ------------------------------ */

    /**
     * reviewStatus 匹配 review_status（审核进度），conversationStatus 匹配 status（对话生命周期）。
     * 两者是不同维度，允许同时传入。
     */
    private String aiConversationWhere(String reviewStatus, String conversationStatus, String userId,
                                       List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (reviewStatus != null) {
            where.append(" AND c.review_status = ?");
            args.add(reviewStatus);
        }
        if (conversationStatus != null) {
            where.append(" AND c.status = ?");
            args.add(conversationStatus);
        }
        if (userId != null) {
            where.append(" AND c.requester_id = ?");
            args.add(userId);
        }
        return where.toString();
    }

    public long countAiConversations(String reviewStatus, String conversationStatus, String userId) {
        List<Object> args = new ArrayList<>();
        String where = aiConversationWhere(reviewStatus, conversationStatus, userId, args);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM ai_conversations c" + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<AiConversationRow> findAiConversations(String reviewStatus, String conversationStatus,
                                                       String userId, int limit, int offset) {
        List<Object> args = new ArrayList<>();
        String where = aiConversationWhere(reviewStatus, conversationStatus, userId, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query(AI_CONVERSATION_SELECT + where
            + " ORDER BY c.created_at DESC, c.id LIMIT ? OFFSET ?", AI_CONVERSATION_MAPPER, args.toArray());
    }

    public Optional<AiConversationRow> findAiConversationById(String id) {
        return jdbc.query(AI_CONVERSATION_SELECT + " WHERE c.id = ?", AI_CONVERSATION_MAPPER, id)
            .stream().findFirst();
    }

    public List<AiMessageRow> findAiMessages(String conversationId) {
        return jdbc.query("""
            SELECT id, role, content, refusal_reason, image_id, created_at
              FROM ai_messages WHERE conversation_id = ?
             ORDER BY created_at, CASE WHEN role = 'USER' THEN 0 ELSE 1 END
            """, AI_MESSAGE_MAPPER, conversationId);
    }

    public int updateAiReview(String id, String reviewStatus, String reviewerId, String note) {
        return jdbc.update("""
            UPDATE ai_conversations SET review_status = ?, reviewed_by = ?, reviewed_at = NOW(), review_note = ?
             WHERE id = ?
            """, reviewStatus, reviewerId, note, id);
    }

    /**
     * 物理删除一段对话及其派生数据。
     *
     * 顺序不能改：引用 → 消息 → 图片 → 对话 → 来源。引用挂在消息上，
     * 来源又被其他消息引用，先删对话会让"哪些来源没人用了"再也查不出来。
     * 返回对话删除行数，0 表示调用方读到的 id 已经消失。
     */
    public int deleteAiConversationCascade(String id) {
        List<String> sourceIds = jdbc.queryForList("""
            SELECT c.source_id FROM ai_citations c
              JOIN ai_messages m ON m.id = c.ai_message_id WHERE m.conversation_id = ?
            """, String.class, id);
        List<String> imageIds = jdbc.queryForList(
            "SELECT DISTINCT image_id FROM ai_messages WHERE conversation_id = ? AND image_id IS NOT NULL",
            String.class, id);

        jdbc.update("DELETE FROM ai_citations WHERE ai_message_id IN (SELECT id FROM ai_messages WHERE conversation_id = ?)", id);
        jdbc.update("DELETE FROM ai_messages WHERE conversation_id = ?", id);
        if (!imageIds.isEmpty()) {
            jdbc.update("DELETE FROM ai_images WHERE id IN (" + placeholders(imageIds.size()) + ")"
                + " AND NOT EXISTS (SELECT 1 FROM ai_messages m WHERE m.image_id = ai_images.id)", imageIds.toArray());
        }
        int deleted = jdbc.update("DELETE FROM ai_conversations WHERE id = ?", id);
        if (!sourceIds.isEmpty()) {
            jdbc.update("DELETE FROM ai_sources WHERE id IN (" + placeholders(sourceIds.size()) + ")"
                + " AND id NOT IN (SELECT source_id FROM ai_citations)", sourceIds.toArray());
        }
        return deleted;
    }

    /* ------------------------------ 提醒投递台账 ------------------------------ */

    public record DeliveryRow(
        String id, String channel, String status, int attempts, String note,
        String recipientName, String createdAt, String updatedAt) { }

    /**
     * 投递记录只读查询。keyword 匹配接收人显示名或投递备注。
     * 不返回 openid、订阅凭据、手机号或药品明细：台账用于排查送达，不是健康档案的第二入口。
     */
    public long countDeliveries(String channel, String status, String keyword) {
        List<Object> args = new ArrayList<>();
        String where = deliveryWhere(channel, status, keyword, args);
        Long total = jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_deliveries d LEFT JOIN users u ON u.id = d.user_id" + where,
            Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    public List<DeliveryRow> findDeliveries(String channel, String status, String keyword, int limit, int offset) {
        List<Object> args = new ArrayList<>();
        String where = deliveryWhere(channel, status, keyword, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("""
            SELECT d.id, d.channel, d.status, d.attempts, d.note, d.created_at, d.updated_at,
                   u.display_name AS recipient_name
              FROM reminder_deliveries d
              LEFT JOIN users u ON u.id = d.user_id
            """ + where + " ORDER BY d.created_at DESC, d.id DESC LIMIT ? OFFSET ?",
            DELIVERY_MAPPER, args.toArray());
    }

    /** 计数与查询共用同一份 WHERE，避免"总数 37、翻页却空"的偏差 */
    private String deliveryWhere(String channel, String status, String keyword, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (channel != null) {
            where.append(" AND d.channel = ?");
            args.add(channel);
        }
        if (status != null) {
            where.append(" AND d.status = ?");
            args.add(status);
        }
        if (keyword != null) {
            String like = "%" + escapeLike(keyword) + "%";
            where.append(" AND (u.display_name LIKE ? OR d.note LIKE ?)");
            args.add(like);
            args.add(like);
        }
        return where.toString();
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static final RowMapper<DeliveryRow> DELIVERY_MAPPER = (rs, i) -> new DeliveryRow(
        rs.getString("id"), rs.getString("channel"), rs.getString("status"), rs.getInt("attempts"),
        rs.getString("note"), rs.getString("recipient_name"),
        iso(rs.getTimestamp("created_at")), iso(rs.getTimestamp("updated_at")));

    /* ------------------------------ 新增映射 ------------------------------ */

    private static final RowMapper<MedicineAdminRow> MEDICINE_ADMIN_MAPPER = (rs, i) -> new MedicineAdminRow(
        rs.getString("id"), rs.getString("name"), rs.getString("display_name"),
        rs.getString("trade_name"), rs.getString("dosage_form"), rs.getString("manufacturer"),
        rs.getString("approval_number"), rs.getString("category_id"),
        rs.getString("category_type"), rs.getString("category_name"), rs.getString("barcode"),
        rs.getString("spec"), rs.getString("batch_no"), rs.getString("applicable_population"),
        rs.getString("expiry_date"), rs.getInt("leaflet_count"), rs.getInt("published_leaflet_count"),
        rs.getString("status"));

    private static final RowMapper<CategoryRow> CATEGORY_MAPPER = (rs, i) -> new CategoryRow(
        rs.getString("id"), rs.getString("name"), rs.getString("code"), rs.getString("category_type"),
        rs.getInt("active_version"), rs.getString("status"));

    private static final RowMapper<InteractionAdminRow> INTERACTION_MAPPER = (rs, i) -> new InteractionAdminRow(
        rs.getString("id"), rs.getString("drug_a"), rs.getString("drug_b"), rs.getString("risk"),
        rs.getString("summary"), rs.getString("advice"), rs.getString("source_title"),
        rs.getString("source_version"), rs.getString("status"));

    private static final RowMapper<AnnouncementRow> ANNOUNCEMENT_MAPPER = (rs, i) -> new AnnouncementRow(
        rs.getString("id"), rs.getString("title"), rs.getString("content"),
        rs.getString("salutation"), rs.getString("signature"), rs.getString("sign_date"), rs.getString("status"),
        rs.getString("published_by"), iso(rs.getTimestamp("published_at")),
        iso(rs.getTimestamp("created_at")), iso(rs.getTimestamp("updated_at")));

    private static final RowMapper<AiConversationRow> AI_CONVERSATION_MAPPER = (rs, i) -> new AiConversationRow(
        rs.getString("id"), rs.getString("user_id"), rs.getString("user_name"),
        rs.getString("profile_id"), rs.getString("profile_name"), rs.getString("title"),
        rs.getString("status"), rs.getString("review_status"), rs.getString("reviewed_by"),
        iso(rs.getTimestamp("reviewed_at")), rs.getString("review_note"),
        iso(rs.getTimestamp("created_at")), rs.getInt("message_count"),
        rs.getString("last_user_question"));

    private static final RowMapper<AiMessageRow> AI_MESSAGE_MAPPER = (rs, i) -> new AiMessageRow(
        rs.getString("id"), rs.getString("role"), rs.getString("content"), rs.getString("refusal_reason"),
        rs.getString("image_id"), iso(rs.getTimestamp("created_at")));

    private static final String LEAFLETS = """
        SELECT l.*, u.display_name AS reviewer_name FROM medicine_leaflets l
          LEFT JOIN users u ON u.id=l.reviewed_by
        """;
    private static final RowMapper<AdminDtos.LeafletView> LEAFLET_ROW = (rs, i) ->
        new AdminDtos.LeafletView(rs.getString("id"), rs.getString("medicine_id"),
            rs.getString("title"), rs.getString("version_label"), rs.getString("content"),
            rs.getString("ingredients"), rs.getString("indications"), rs.getString("dosage"),
            rs.getString("contraindications"), rs.getString("adverse_reactions"), rs.getString("precautions"),
            rs.getString("special_populations"), rs.getString("interactions"),
            rs.getString("status"), rs.getString("reviewed_by"), rs.getString("reviewer_name"),
            iso(rs.getTimestamp("published_at")));

    public boolean hasMedicine(String id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM medicines WHERE id=?", Integer.class, id) > 0;
    }

    public List<AdminDtos.LeafletView> leaflets(String medicineId) {
        return jdbc.query(LEAFLETS + " WHERE l.medicine_id=? ORDER BY l.published_at DESC,l.id DESC",
            LEAFLET_ROW, medicineId);
    }

    public Optional<AdminDtos.LeafletView> leaflet(String id, boolean lock) {
        return jdbc.query(LEAFLETS + " WHERE l.id=?" + (lock ? " FOR UPDATE" : ""), LEAFLET_ROW, id)
            .stream().findFirst();
    }

    public void insertLeaflet(String id, String medicineId, AdminDtos.LeafletRequest data) {
        jdbc.update("""
            INSERT INTO medicine_leaflets (id,medicine_id,title,version_label,content,
                                           ingredients,indications,dosage,contraindications,
                                           adverse_reactions,precautions,special_populations,interactions,status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'DRAFT')
            """, id, medicineId, data.title(), data.versionLabel(), data.content(),
            data.ingredients(), data.indications(), data.dosage(), data.contraindications(),
            data.adverseReactions(), data.precautions(), data.specialPopulations(), data.interactions());
    }

    public void updateLeaflet(String id, AdminDtos.LeafletRequest data) {
        jdbc.update("""
            UPDATE medicine_leaflets SET title=?,version_label=?,content=?,
                   ingredients=?,indications=?,dosage=?,contraindications=?,
                   adverse_reactions=?,precautions=?,special_populations=?,interactions=?
            WHERE id=?
            """, data.title(), data.versionLabel(), data.content(),
            data.ingredients(), data.indications(), data.dosage(), data.contraindications(),
            data.adverseReactions(), data.precautions(), data.specialPopulations(), data.interactions(), id);
    }

    public void setLeafletStatus(String id, String status, String reviewer) {
        switch (status) {
            case "PUBLISHED" -> jdbc.update("""
                UPDATE medicine_leaflets SET status='PUBLISHED',reviewed_by=?,published_at=CURRENT_TIMESTAMP(6)
                WHERE id=?
                """, reviewer, id);
            case "DRAFT" -> jdbc.update("""
                UPDATE medicine_leaflets SET status='DRAFT',reviewed_by=NULL,published_at=NULL WHERE id=?
                """, id);
            case "RETIRED" -> jdbc.update("UPDATE medicine_leaflets SET status='RETIRED' WHERE id=?", id);
            default -> throw new IllegalArgumentException("说明书状态无效");
        }
    }
}
