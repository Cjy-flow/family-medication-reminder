package com.example.medremind.repository;

import com.example.medremind.service.CryptoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 用药提醒的数据访问。
 *
 * 任务表只存"哪条计划、什么时候、什么状态"，其余展示字段全在计划侧（药名、剂量、频次、来源）
 * 或药品表侧。所以读取一律走 JOIN，而不是把 plan 的字段冗余到每一条任务上——
 * 冗余意味着改计划时要同步更新成百上千条任务，漏一条就会出现"同一个计划里两种剂量"。
 */
@Repository
public class ReminderRepository {

    /** 任务 + 所属计划 + 药品 + 档案 的扁平结果 */
    public record TaskRow(
        String id, String planId, String profileId, String medicineId, String medicineName,
        String dosageText, String frequencyText, String sourceType,
        String prescriptionVersionId, String specialRequestId, String creatorName,
        String startDate, String endDate, Integer durationDays, Integer intervalDays,
        String planStatus, String deletedAt,
        String scheduledAt, String status, String postponedUntil, String sourceTaskId,
        /** 档案显示名：列表要直接展示，避免前端再拉一次档案列表来对照 */
        String profileName,
        /** 计划暂停时刻（ISO）：NULL=正常运行；非 NULL=已暂停，前端据此显示状态与"恢复"入口 */
        String planPausedAt) { }

    /**
     * 计划周期字段在库里是 schedule_rule 这个 JSON 容器里的键。
     *
     * 曾经用 MySQL 的 JSON_EXTRACT 直接在 SQL 里取，直到测试第一次真实跑到这条查询
     * 才发现 H2 没有这个函数（此前所有测试都 mock 掉了仓储层，SQL 从未在测试库执行过）。
     * 现在改为把 JSON 原文取回、在 Java 里解析：跨库一致，缺键时也能在这里兜成 NULL，
     * 而不是让一条旧数据把整列查询炸成 500。
     */
    private static final String BASE_SQL = """
        SELECT t.id, t.plan_id, t.scheduled_at, t.status, t.postponed_until, t.source_task_id,
               p.profile_id, p.medicine_id, p.dosage_text, p.frequency_text, p.source_type,
               p.prescription_version_id, p.special_request_id, p.start_date, p.end_date,
               p.status AS plan_status, p.deleted_at, p.paused_at, p.schedule_rule,
               m.display_name AS medicine_name,
               pr.display_name AS profile_name,
               COALESCE((SELECT o.provided_name FROM plan_origins o WHERE o.plan_id=p.id),creator.display_name) AS creator_name
          FROM reminder_tasks t
          JOIN medication_plans p ON p.id = t.plan_id
          JOIN medicines m ON m.id = p.medicine_id
          JOIN medication_profiles pr ON pr.id = p.profile_id
          LEFT JOIN users creator ON creator.id = p.created_by
        """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CryptoService crypto;

    public ReminderRepository(JdbcTemplate jdbc, ObjectMapper json, CryptoService crypto) {
        this.jdbc = jdbc;
        this.json = json;
        this.crypto = crypto;
    }

    /** 解析 schedule_rule 里的整数字段；缺键、空值或格式异常都返回 null，交给上层兜底 */
    private Integer ruleInteger(String rule, String key) {
        JsonNode node = readRule(rule);
        return node != null && node.has(key) && node.get(key).canConvertToInt() ? node.get(key).asInt() : null;
    }

    /** schedule_rule 里的时间点个数；异常或缺失返回 0（调用方按"至少 1 次"兜底） */
    private int ruleTimesCount(String rule) {
        JsonNode node = readRule(rule);
        return node == null || !node.path("times").isArray() ? 0 : node.get("times").size();
    }

    private JsonNode readRule(String rule) {
        if (rule == null || rule.isBlank() || "null".equals(rule)) return null;
        try { return json.readTree(rule); } catch (Exception e) { return null; }
    }

    private RowMapper<TaskRow> mapper() {
        return (rs, index) -> new TaskRow(
            rs.getString("id"),
            rs.getString("plan_id"),
            rs.getString("profile_id"),
            rs.getString("medicine_id"),
            rs.getString("medicine_name"),
            // 剂量文本是用户自填的用药说明，入库加密、出库解密；旧明文原样返回
            crypto.decrypt(rs.getString("dosage_text")),
            rs.getString("frequency_text"),
            rs.getString("source_type"),
            rs.getString("prescription_version_id"),
            rs.getString("special_request_id"),
            rs.getString("creator_name"),
            rs.getString("start_date"),
            rs.getString("end_date"),
            ruleInteger(rs.getString("schedule_rule"), "durationDays"),
            ruleInteger(rs.getString("schedule_rule"), "intervalDays"),
            rs.getString("plan_status"),
            iso(rs.getTimestamp("deleted_at")),
            iso(rs.getTimestamp("scheduled_at")),
            rs.getString("status"),
            iso(rs.getTimestamp("postponed_until")),
            rs.getString("source_task_id"),
            rs.getString("profile_name"),
            iso(rs.getTimestamp("paused_at")));
    }

    /**
     * 列表查询。
     *
     * 排序刻意把"已删除计划的残留任务"放最后：它们只是历史事实，不该再占据待办的位置，
     * 但也不能隐藏——否则用户会以为记录丢了。这与前端列表分组里的"计划已删除"标记是同一个判断。
     */
    public List<TaskRow> findTasks(String profileId, String status, LocalDateTime from) {
        return findTasks(List.of(profileId), status, from, null);
    }

    public List<TaskRow> findTasks(List<String> profiles, String status, LocalDateTime from, LocalDateTime until) {
        if (profiles.isEmpty()) return List.of();
        String marks = String.join(",", profiles.stream().map(id -> "?").toList());
        StringBuilder sql = new StringBuilder(BASE_SQL)
            .append(" WHERE p.care_pending=0 AND p.profile_id IN (").append(marks)
            .append(") AND t.status <> 'CANCELLED' AND t.scheduled_at >= ?");
        List<Object> args = new ArrayList<>(profiles);
        args.add(Timestamp.valueOf(from));
        if (until != null) {
            sql.append(" AND t.scheduled_at < ?");
            args.add(Timestamp.valueOf(until));
        }

        if (status != null && !status.isBlank()) {
            sql.append(" AND t.status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY (p.deleted_at IS NOT NULL), t.scheduled_at");

        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    /**
     * 取若干计划的**全部**任务（含已取消、含更早日期）。
     *
     * 延后计数必须看整条谱系：一剂的根可能在前几天，作废的载体也可能在昨天。
     * 只取"今天及以后"会算出错误的已延后次数，进而让"还能延后几次"显示错。
     */
    public List<TaskRow> findTasksOfPlans(List<String> planIds) {
        if (planIds == null || planIds.isEmpty()) return List.of();
        String marks = String.join(",", planIds.stream().map(id -> "?").toList());
        return jdbc.query(BASE_SQL + " WHERE t.plan_id IN (" + marks + ")", mapper(), planIds.toArray());
    }

    /** 计划是否存在且属于该档案；用于写操作前置校验 */
    public boolean planBelongsToProfile(String planId, String profileId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM medication_plans WHERE id = ? AND profile_id = ?", Integer.class, planId, profileId);
        return count != null && count > 0;
    }

    /* --------------------------------- 写入 --------------------------------- */

    /** 药品的最小信息。是否特殊管理由 catalog 判定，不接受调用方传入——那是可以被伪造的输入 */
    public record MedicineRef(String id, String displayName, boolean special, String categoryType) { }

    public MedicineRef findPublishedMedicine(String medicineId) {
        List<MedicineRef> rows = jdbc.query("""
            SELECT m.id, m.display_name, (spc.id IS NOT NULL OR c.category_type IN ('SPECIAL','CONTROLLED')) AS special, c.category_type
              FROM medicines m
              JOIN medicine_categories c ON c.id=m.category_id AND c.status='ACTIVE'
              LEFT JOIN special_medicine_catalog spc
                     ON spc.medicine_id = m.id AND spc.status = 'ACTIVE'
                    AND (spc.effective_to IS NULL OR spc.effective_to > NOW())
             WHERE m.id = ? AND m.status = 'PUBLISHED'
            """,
            (rs, index) -> new MedicineRef(rs.getString("id"), rs.getString("display_name"), rs.getBoolean("special"), rs.getString("category_type")),
            medicineId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 是否持有该档案的「代录用药计划」授权。
     *
     * 三个条件都要满足：照护关系有效、授权未被撤销、未过期。
     * 少判任何一条，被撤销的照护关系就会继续给他人的档案添加提醒。
     */
    public boolean hasAddOtcAuthorization(String profileId, String userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*) FROM family_relations r
              JOIN care_authorizations a ON a.family_relation_id = r.id
             WHERE r.profile_id = ? AND r.related_user_id = ? AND r.status = 'ACTIVE'
               AND a.permission_code = 'ADD_OTC_REMINDER' AND a.revoked_at IS NULL
               AND (a.expires_at IS NULL OR a.expires_at > NOW())
            """, Integer.class, profileId, userId);
        return count != null && count > 0;
    }

    /** 冲突计划的关键信息，用于拼出"已有哪条计划在冲突"的可执行提示 */
    public record PlanSpan(String planId, String medicineName, String frequencyText, String startDate, String endDate) { }

    /**
     * 找同一档案、同一药品，且服药日期区间与 [first, last] 重叠的生效计划。
     *
     * 只比区间重叠，不做"药品维度一票否决"：同一个药吃完一个疗程、过段时间再开一个，
     * 是正常用法，无条件拦截会误伤，还会逼用户去改历史计划。
     * 已软删除的计划不算冲突——它只是历史记录。
     */
    public PlanSpan findConflictingPlan(String profileId, String medicineId, LocalDate first, LocalDate last) {
        List<PlanSpan> rows = jdbc.query("""
            SELECT p.id, m.display_name, p.frequency_text, p.start_date, p.end_date
              FROM medication_plans p
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.care_pending=0 AND p.profile_id = ? AND p.medicine_id = ?
               AND p.deleted_at IS NULL AND p.status = 'ACTIVE'
               AND p.start_date <= ? AND p.end_date >= ?
             ORDER BY p.start_date
             LIMIT 1
            """,
            (rs, index) -> new PlanSpan(rs.getString("id"), rs.getString("display_name"),
                rs.getString("frequency_text"), rs.getString("start_date"), rs.getString("end_date")),
            profileId, medicineId, Date.valueOf(last), Date.valueOf(first));
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void insertPlan(String id, String profileId, String medicineId, String sourceType, String createdBy,
                           String dosageText, String frequencyText, String scheduleRule,
                           LocalDate startDate, LocalDate endDate) {
        insertPlan(id, profileId, medicineId, sourceType, createdBy, dosageText, null, null,
            frequencyText, null, null, null, scheduleRule, startDate, endDate, null);
    }

    /**
     * 带剂量与库存信息的计划。
     *
     * 库存直接记在计划上：一个正在服用的计划对应一盒/一瓶药，
     * 再单独建库存台账会引入"计划和库存谁先建"的先后依赖，演示系统不需要这层复杂度。
     */
    public void insertPlan(String id, String profileId, String medicineId, String sourceType, String createdBy,
                           String dosageText, java.math.BigDecimal doseAmount, String doseUnit,
                           String frequencyText, java.math.BigDecimal totalQuantity,
                           java.math.BigDecimal remainingQuantity, String quantityUnit,
                           String scheduleRule, LocalDate startDate, LocalDate endDate, LocalDate expiryDate) {
        jdbc.update("""
            INSERT INTO medication_plans (id, profile_id, medicine_id, source_type, created_by,
                   dosage_text, dose_amount, dose_unit, frequency_text, total_quantity, remaining_quantity,
                   quantity_unit, schedule_rule, start_date, end_date, expiry_date, status)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
            """, id, profileId, medicineId, sourceType, createdBy, crypto.encrypt(dosageText), doseAmount, doseUnit,
            frequencyText, totalQuantity, remainingQuantity, quantityUnit, scheduleRule,
            Date.valueOf(startDate), endDate == null ? null : Date.valueOf(endDate),
            expiryDate == null ? null : Date.valueOf(expiryDate));
    }

    /**
     * 写入"证明复核通过"产生的正式计划。
     *
     * 与 insertPlan 分开，而不是给它加两个可空参数：那样 OTC 那条链路的调用点
     * 也会多出 prescription_version_id / special_request_id 两个它永远用不上的参数，
     * "这条计划到底由什么产生"就变得含糊了——而 source_type 的全部意义正在于此。
     */
    public void insertSpecialProofPlan(String id, String profileId, String medicineId, String createdBy,
                                       String prescriptionVersionId, String specialRequestId,
                                       String dosageText, String frequencyText, String scheduleRule,
                                       LocalDate startDate, LocalDate endDate) {
        jdbc.update("""
            INSERT INTO medication_plans (id, profile_id, medicine_id, source_type, prescription_version_id,
                   special_request_id, created_by, dosage_text, frequency_text, schedule_rule,
                   start_date, end_date, status)
            VALUES (?, ?, ?, 'SPECIAL_PROOF', ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
            """, id, profileId, medicineId, prescriptionVersionId, specialRequestId, createdBy,
            crypto.encrypt(dosageText), frequencyText, scheduleRule, Date.valueOf(startDate), Date.valueOf(endDate));
    }

    /**
     * 写入一条任务；若该计划该时刻已有被作废的行，则「复活」它。
     *
     * uk_plan_schedule(plan_id, scheduled_at) 这个唯一键**不排除 CANCELLED 行**，
     * 所以直接 INSERT 在"这个时刻曾经有过任务、后来被作废/缩短周期"时必然撞唯一键。
     * 复活比重建更对：既有服药记录通过 reminder_task_id 指向的正是那一行。
     */
    public String upsertTask(String planId, LocalDateTime scheduledAt, String status) {
        // 先查后写（而不是先写后救）：唯一键不排除 CANCELLED，直接 INSERT 会撞键
        List<String> existing = jdbc.queryForList(
            "SELECT id FROM reminder_tasks WHERE plan_id = ? AND scheduled_at = ?",
            String.class, planId, Timestamp.valueOf(scheduledAt));
        if (!existing.isEmpty()) {
            jdbc.update("UPDATE reminder_tasks SET status = ?, postponed_until = NULL, source_task_id = NULL WHERE id = ?",
                status, existing.get(0));
            return existing.get(0);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status) VALUES (?, ?, ?, ?)",
            id, planId, Timestamp.valueOf(scheduledAt), status);
        return id;
    }

    /**
     * 延后时的新载体：带 source_task_id 指回原任务，谱系靠它串起来。
     *
     * 同样是"先查后写"而不是直接 INSERT，而且这里更容易踩到：
     * 连续两次延后若落在同一分钟，目标时刻完全相同，而唯一键 uk_plan_schedule
     * 不排除刚被作废的旧载体——直接插入会撞键。
     * 撞键的表现是 409「数据已存在或与现有记录冲突」，用户看到的是"延后失败"，
     * 完全看不出是时间精度导致的。复活那一行并改指向新的前驱，语义上正是我们要的。
     */
    public String upsertCarrierTask(String planId, LocalDateTime scheduledAt, String sourceTaskId) {
        List<String> existing = jdbc.queryForList(
            "SELECT id FROM reminder_tasks WHERE plan_id = ? AND scheduled_at = ?",
            String.class, planId, Timestamp.valueOf(scheduledAt));
        if (!existing.isEmpty()) {
            jdbc.update("UPDATE reminder_tasks SET status = 'PENDING', postponed_until = NULL, source_task_id = ? WHERE id = ?",
                sourceTaskId, existing.get(0));
            return existing.get(0);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status, source_task_id)
            VALUES (?, ?, ?, 'PENDING', ?)
            """, id, planId, Timestamp.valueOf(scheduledAt), sourceTaskId);
        return id;
    }

    public void updateTaskStatus(String taskId, String status, LocalDateTime postponedUntil) {
        jdbc.update("UPDATE reminder_tasks SET status = ?, postponed_until = ? WHERE id = ?",
            status, postponedUntil == null ? null : Timestamp.valueOf(postponedUntil), taskId);
    }

    /**
     * 把谱系里其它仍处于待服药的载体作废。
     *
     * 一剂药在任何时刻只能有一个待办。取消延后要作废衍生任务、延后要作废旧的待办载体，
     * 两处都需要它——若只作废其中一个，用户会在列表里看到同一剂药的两条待办。
     */
    public int cancelTasksExcept(List<String> taskIds, String keepTaskId, String... onlyStatuses) {
        if (taskIds.isEmpty()) return 0;
        String marks = String.join(",", taskIds.stream().map(id -> "?").toList());
        String statuses = String.join(",", java.util.Arrays.stream(onlyStatuses).map(s -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(keepTaskId);
        args.addAll(taskIds);
        args.addAll(List.of(onlyStatuses));
        return jdbc.update("UPDATE reminder_tasks SET status = 'CANCELLED', postponed_until = NULL "
            + "WHERE id <> ? AND id IN (" + marks + ") AND status IN (" + statuses + ")", args.toArray());
    }

    public TaskRow findTaskById(String taskId) {
        List<TaskRow> rows = jdbc.query(BASE_SQL + " WHERE t.id = ?", mapper(), taskId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void insertRecord(String id, String taskId, String action, String medicineName,
                             String actorId, String actorRole, String note) {
        jdbc.update("""
            INSERT INTO medication_records (id, reminder_task_id, action, medicine_name, actor_id, actor_role, actual_at, note)
            VALUES (?, ?, ?, ?, ?, ?, NOW(), ?)
            """, id, taskId, action, medicineName, actorId, actorRole, note);
    }

    /** 服药记录视图。药名优先取记录里的快照（V4 新增列），取不到才回落到药品当前名 */
    public record RecordRow(String id, String reminderTaskId, String profileId, String medicineName, String action,
                            String actorName, String actorRole, String actualAt, String note, String profileName) { }

    /* ------------------------------ 排期重算 --------------------------------- */

    /** 任务写入结果：是新建的还是复活了既有的——前端要分别显示"新增"与"恢复" */
    public record UpsertResult(String id, boolean revived) { }

    public UpsertResult upsertTaskReporting(String planId, LocalDateTime scheduledAt, String status) {
        List<String> existing = jdbc.queryForList(
            "SELECT id FROM reminder_tasks WHERE plan_id = ? AND scheduled_at = ?",
            String.class, planId, Timestamp.valueOf(scheduledAt));
        if (!existing.isEmpty()) {
            jdbc.update("UPDATE reminder_tasks SET status = ?, postponed_until = NULL, source_task_id = NULL WHERE id = ?",
                status, existing.get(0));
            return new UpsertResult(existing.get(0), true);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks (id, plan_id, scheduled_at, status) VALUES (?, ?, ?, ?)",
            id, planId, Timestamp.valueOf(scheduledAt), status);
        return new UpsertResult(id, false);
    }

    /**
     * 该时刻是否已有任何一行（含已作废）。
     *
     * 判断"能不能改到这个时间"必须连已作废的行一起看：唯一键 uk_plan_schedule
     * 不排除 CANCELLED，UPDATE 撞到它同样会失败——只看在用行的检查拦不住。
     */
    public boolean taskExistsAt(String planId, LocalDateTime scheduledAt) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_tasks WHERE plan_id = ? AND scheduled_at = ?",
            Integer.class, planId, Timestamp.valueOf(scheduledAt));
        return count != null && count > 0;
    }

    /** 剂量属于计划而不是单条任务：同一个计划里出现两种剂量，本身就是数据问题 */
    public void updatePlanDosage(String planId, String dosageText) {
        // 自由文本只有在单次用量完整、无歧义时才能覆盖数值。否则停止按旧剂量推算或自动扣减。
        var match = java.util.regex.Pattern.compile("(?i)^(?:每次|一次)?[ ]*([0-9]{1,7}(?:[.][0-9]{1,2})?)[ ]*(片|粒|袋|支|毫升|ml|滴|喷)$")
            .matcher(dosageText.trim());
        boolean explicit = match.matches() && new java.math.BigDecimal(match.group(1)).signum()>0;
        jdbc.update("UPDATE medication_plans SET dosage_text=?,dose_amount=?,dose_unit=? WHERE id=?",
            crypto.encrypt(dosageText),explicit?new java.math.BigDecimal(match.group(1)):null,
            explicit?match.group(2):null,planId);
    }

    public void updateTaskSchedule(String taskId, LocalDateTime scheduledAt) {
        jdbc.update("UPDATE reminder_tasks SET scheduled_at = ? WHERE id = ?",
            Timestamp.valueOf(scheduledAt), taskId);
    }

    /**
     * 回写计划的时间点、间隔与周期。
     *
     * schedule_rule 与 frequency_text 必须一起更新：前者是事实来源，后者是给人和检索用的冗余文案，
     * 只改一个就会出现"列表显示每日 3 次、实际只有 2 个时间点"这类不一致。
     */
    public void updatePlanSchedule(String planId, String scheduleRule, String frequencyText,
                                   LocalDate startDate, LocalDate endDate) {
        jdbc.update("""
            UPDATE medication_plans SET schedule_rule = ?, frequency_text = ?, start_date = ?, end_date = ?
             WHERE id = ?
            """, scheduleRule, frequencyText, Date.valueOf(startDate), Date.valueOf(endDate), planId);
    }

    /* --------------------------------- 日历 --------------------------------- */

    /**
     * 某档案在 [from, to) 内的任务，含已取消的。
     *
     * 日历不做 `status <> 'CANCELLED'` 过滤：作废的载体是延后谱系的一环，
     * 少了它们就回溯不到根，"一剂只算一次"会被算成两次。
     */
    public List<TaskRow> findTasksBetween(String profileId, LocalDateTime from, LocalDateTime to) {
        return jdbc.query(BASE_SQL + " WHERE p.care_pending=0 AND p.profile_id = ? AND t.scheduled_at >= ? AND t.scheduled_at < ?"
            + " ORDER BY t.scheduled_at", mapper(), profileId, Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

    /** 计划 + 该计划最早服药日，用于给计划配色时定一个跨月稳定的顺序 */
    public record PlanFirstDate(String planId, String firstDate) { }

    /**
     * 计划的剂量与库存快照。
     *
     * remainingQuantity 取 COALESCE：历史计划没有 remaining_quantity（这一列是后加的），
     * 但只要有 total_quantity，就按"还没扣减过"处理，显示总数而不是空。
     */
    public record PlanInventory(String planId, String medicineId, String medicineName, String dosageText,
                                java.math.BigDecimal doseAmount, String doseUnit,
                                java.math.BigDecimal totalQuantity, java.math.BigDecimal remainingQuantity,
                                String quantityUnit, String expiryDate,
                                int timesPerDay, int intervalDays) { }

    public record Intake(String task, String action, LocalDateTime at, java.math.BigDecimal amount, String unit) {}

    public List<Intake> intakeFacts(String profileId) {
        return jdbc.query("""
            SELECT r.reminder_task_id,r.action,r.actual_at,
                   COALESCE(r.actual_quantity,a.amount) AS amount,
                   CASE WHEN r.actual_quantity IS NOT NULL THEN r.actual_unit ELSE a.unit END AS unit
            FROM medication_records r
            JOIN reminder_tasks t ON t.id=r.reminder_task_id
            JOIN medication_plans p ON p.id=t.plan_id
            LEFT JOIN (SELECT x.record_id,SUM(x.amount) amount,MIN(b.unit) unit
                       FROM plan_stock_allocations x JOIN plan_stock_boxes b ON b.id=x.box_id
                       JOIN medication_plans bp ON bp.id=b.plan_id AND bp.profile_id=?
                     GROUP BY x.record_id HAVING COUNT(DISTINCT b.unit)=1) a ON a.record_id=r.id
            WHERE p.profile_id=? AND p.care_pending=0 AND t.status='COMPLETED'
              AND r.voided_at IS NULL AND r.action IN ('TAKEN','PARTIAL')
            ORDER BY r.actual_at DESC,r.id DESC
            """, (rs,i) -> new Intake(rs.getString(1),rs.getString(2),rs.getObject(3,LocalDateTime.class),
                rs.getBigDecimal(4),rs.getString(5)),profileId,profileId);
    }

    public List<PlanInventory> planInventories(String profileId) {
        return jdbc.query("""
            SELECT p.id, p.medicine_id, m.display_name, p.dosage_text, p.dose_amount, p.dose_unit,
                   p.total_quantity,
                   CASE WHEN p.quantity_unit IS NULL THEN NULL
                        WHEN EXISTS(SELECT 1 FROM plan_stock_boxes b WHERE b.plan_id=p.id)
                        THEN (SELECT COALESCE(SUM(b.quantity),0) FROM plan_stock_boxes b
                              WHERE b.plan_id=p.id AND b.medicine_id=p.medicine_id AND b.expiry_date>=CURRENT_DATE)
                        ELSE p.remaining_quantity END AS remaining_quantity,
                   p.quantity_unit,
                   CASE WHEN EXISTS(SELECT 1 FROM plan_stock_boxes b WHERE b.plan_id=p.id)
                        THEN (SELECT MIN(b.expiry_date) FROM plan_stock_boxes b WHERE b.plan_id=p.id
                              AND b.medicine_id=p.medicine_id AND b.quantity>0 AND b.expiry_date>=CURRENT_DATE)
                        ELSE p.expiry_date END AS expiry_date, p.schedule_rule
              FROM medication_plans p
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.care_pending=0 AND p.profile_id = ? AND p.status = 'ACTIVE' AND p.deleted_at IS NULL
             ORDER BY p.created_at
            """, (rs, index) -> {
            java.sql.Date expiry = rs.getDate("expiry_date");
            String rule = rs.getString("schedule_rule");
            return new PlanInventory(
                rs.getString("id"),                 rs.getString("medicine_id"), rs.getString("display_name"),
                crypto.decrypt(rs.getString("dosage_text")),
                rs.getBigDecimal("dose_amount"), rs.getString("dose_unit"),
                rs.getBigDecimal("total_quantity"), rs.getBigDecimal("remaining_quantity"),
                rs.getString("quantity_unit"),
                expiry == null ? null : expiry.toLocalDate().toString(),
                Math.max(1, ruleTimesCount(rule)),
                Math.max(1, ruleInteger(rule, "intervalDays") == null ? 1 : ruleInteger(rule, "intervalDays")));
        }, profileId);
    }

    public record ExpiryBox(String planId, String recordId, String date, java.math.BigDecimal quantity, String unit) {}

    /** 包含零余量盒，避免已用完的计划回退到旧汇总。 */
    public List<ExpiryBox> expiryBoxes(String profileId) {
        return jdbc.query("""
            SELECT b.plan_id,b.id,b.expiry_date,b.quantity,b.unit FROM plan_stock_boxes b
            JOIN medication_plans p ON p.id=b.plan_id AND p.medicine_id=b.medicine_id
            WHERE p.care_pending=0 AND p.profile_id=? AND p.status='ACTIVE' AND p.deleted_at IS NULL
            ORDER BY b.expiry_date,b.id
            """,(rs,n)->new ExpiryBox(rs.getString(1),rs.getString(2),rs.getDate(3).toString(),
                rs.getBigDecimal(4),rs.getString(5)),profileId);
    }

    public List<PlanFirstDate> findPlanFirstDates(String profileId) {
        return jdbc.query("""
            SELECT t.plan_id, MIN(DATE(t.scheduled_at)) AS first_date
              FROM reminder_tasks t
              JOIN medication_plans p ON p.id = t.plan_id
             WHERE p.care_pending=0 AND p.profile_id = ?
             GROUP BY t.plan_id
             ORDER BY first_date, t.plan_id
            """,
            (rs, index) -> new PlanFirstDate(rs.getString("plan_id"), rs.getString("first_date")), profileId);
    }

    /** 该档案全部任务覆盖的月份区间；没有任务时返回 null */
    public String[] findMonthRange(String profileId) {
        List<String[]> rows = jdbc.query("""
            SELECT LEFT(CAST(MIN(t.scheduled_at) AS CHAR(19)),7) AS first_month,
                   LEFT(CAST(MAX(t.scheduled_at) AS CHAR(19)),7) AS last_month
              FROM reminder_tasks t
              JOIN medication_plans p ON p.id = t.plan_id
             WHERE p.care_pending=0 AND p.profile_id = ?
            """,
            (rs, index) -> new String[] { rs.getString("first_month"), rs.getString("last_month") }, profileId);
        return rows.isEmpty() || rows.get(0)[0] == null ? null : rows.get(0);
    }

    /* ------------------------------ 计划级操作 ------------------------------ */

    /** 计划级编辑所需的最小信息 */
    public record PlanRef(String id, String profileId, String medicineId, String medicineName,
                          String sourceType, String deletedAt, String createdBy, String pausedAt) { }

    public record Publication(String id, String profile, String sender, String recipient, String recipientName,
                              String username, int revision, boolean active, boolean paused, boolean enabled) {}

    // 旧邀请以来源表认定发送方，随档案交接的计划由接收事务写 shared_by。
    public Publication lockPublication(String id) {
        return jdbc.query("""
            SELECT p.id,p.profile_id,p.status,p.deleted_at,p.paused_at,p.reminder_enabled,p.plan_revision,
                   COALESCE(p.shared_by,CASE WHEN o.invitation_id IS NOT NULL THEN o.provided_by END) AS sender,
                   f.owner_user_id,u.display_name,u.username
              FROM medication_plans p JOIN medication_profiles f ON f.id=p.profile_id AND f.status='ACTIVE'
              LEFT JOIN users u ON u.id=f.owner_user_id AND u.status='ACTIVE' AND u.closed_at IS NULL
              LEFT JOIN plan_origins o ON o.plan_id=p.id
             WHERE p.id=? AND p.care_pending=0 FOR UPDATE
            """, (rs,i) -> new Publication(id,rs.getString("profile_id"),rs.getString("sender"),
                rs.getString("owner_user_id"),rs.getString("display_name"),rs.getString("username"),
                rs.getInt("plan_revision"),"ACTIVE".equals(rs.getString("status")) && rs.getTimestamp("deleted_at")==null,
                rs.getTimestamp("paused_at")!=null,rs.getBoolean("reminder_enabled")),id).stream().findFirst().orElse(null);
    }

    public PlanRef findPlan(String planId) {
        return jdbc.query("""
            SELECT p.id, p.profile_id, p.medicine_id, m.display_name AS medicine_name, p.source_type, p.deleted_at, p.created_by, p.paused_at
              FROM medication_plans p
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.care_pending=0 AND p.id = ?
            """,
            (rs, index) -> new PlanRef(rs.getString("id"), rs.getString("profile_id"), rs.getString("medicine_id"),
                rs.getString("medicine_name"), rs.getString("source_type"), iso(rs.getTimestamp("deleted_at")),
                rs.getString("created_by"), iso(rs.getTimestamp("paused_at"))),
            planId).stream().findFirst().orElse(null);
    }

    /* ------------------------------ 暂停与恢复 ------------------------------ */

    /**
     * 保存计划时可以选择"先不开启提醒"。
     * 未启用的计划不生成任何待服剂次，因此列表里不会出现"待服 0 个剂次"的假进行中计划；
     * 开启时由 ReminderService 按 schedule_rule 重算排期。
     */
    public void setReminderEnabled(String planId, boolean enabled) {
        jdbc.update("UPDATE medication_plans SET reminder_enabled = ? WHERE id = ?", enabled ? 1 : 0, planId);
    }

    /** 兼容 MySQL(TINYINT) 与 H2(BOOLEAN/INT) 的取值差异；缺列或空值按启用处理 */
    public boolean isReminderEnabled(String planId) {
        List<Object> rows = jdbc.queryForList("SELECT reminder_enabled FROM medication_plans WHERE id = ?",
            Object.class, planId);
        if (rows.isEmpty() || rows.get(0) == null) return true;
        Object value = rows.get(0);
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.intValue() != 0;
        String text = String.valueOf(value);
        return !("0".equals(text) || "false".equalsIgnoreCase(text));
    }

    /** 开启提醒所需的原始排期：未启用的计划没有任务，只能从计划本身读回 */
    public record PlanSchedule(String startDate, String endDate, String scheduleRule) { }

    public PlanSchedule findPlanSchedule(String planId) {
        return jdbc.query("SELECT start_date, end_date, schedule_rule FROM medication_plans WHERE id = ?",
            (rs, index) -> {
                Date start = rs.getDate("start_date");
                Date end = rs.getDate("end_date");
                return new PlanSchedule(start == null ? null : start.toLocalDate().toString(),
                    end == null ? null : end.toLocalDate().toString(), rs.getString("schedule_rule"));
            }, planId).stream().findFirst().orElse(null);
    }

    /** 暂停计划：只标记时刻，不动 status——"已暂停"与"已停止"是两件事，后者不可恢复 */
    public void pausePlan(String planId) {
        jdbc.update("UPDATE medication_plans SET paused_at = NOW() WHERE id = ?", planId);
    }

    /** 恢复计划：清掉暂停标记，排期由服务层按 schedule_rule 重算 */
    public void clearPausedAt(String planId) {
        jdbc.update("UPDATE medication_plans SET paused_at = NULL WHERE id = ?", planId);
    }

    /**
     * 作废该计划未来仍待服的剂次（暂停用）。与删除计划的 cancelPendingTasksOfPlan 相比：
     * 只动未来、保留 POSTPONED 根任务——暂停前已经延后的谱系不做破坏，"取消延后"仍可用。
     */
    public int cancelFuturePendingTasks(String planId) {
        return jdbc.update("UPDATE reminder_tasks SET status = 'CANCELLED', postponed_until = NULL "
            + "WHERE plan_id = ? AND status = 'PENDING' AND scheduled_at > ?",
            planId, Timestamp.valueOf(LocalDateTime.now()));
    }

    /** 计划的排期规则原文（JSON），恢复时从这里取 times / intervalDays / durationDays */
    public String planRule(String planId) {
        List<String> rows = jdbc.queryForList("SELECT schedule_rule FROM medication_plans WHERE id = ?",
            String.class, planId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 换药只改计划上的一列。
     *
     * 历史服药记录不会被改写：记录表存的是写入那一刻的药名快照（V4 新增列），
     * 换药后旧记录仍显示旧药名——那是事实，他当时吃的确实是旧药。
     */
    public void updatePlanMedicine(String planId, String medicineId) {
        jdbc.update("UPDATE medication_plans SET medicine_id = ? WHERE id = ?", medicineId, planId);
    }

    /** 软删除计划。不做物理删除：该计划下的历史服药记录必须继续可读 */
    public void softDeletePlan(String planId) {
        jdbc.update("UPDATE medication_plans SET deleted_at = NOW(), status = 'STOPPED' WHERE id = ?", planId);
    }

    /** 作废该计划下仍待服的剂次，返回条数 */
    public int cancelPendingTasksOfPlan(String planId) {
        return jdbc.update("UPDATE reminder_tasks SET status = 'CANCELLED', postponed_until = NULL "
            + "WHERE plan_id = ? AND status IN ('PENDING', 'POSTPONED')", planId);
    }

    /** 记录查询的公共部分：列表与单条共用，避免两处 SELECT 各自演化后字段对不上 */
    private static final String RECORD_SQL = """
        SELECT r.id, r.reminder_task_id, r.action, r.actor_role, r.actual_at, r.note,
               COALESCE(r.medicine_name, m.display_name) AS medicine_name,
               u.display_name AS actor_name,
               p.profile_id, pr.display_name AS profile_name
          FROM medication_records r
          JOIN reminder_tasks t ON t.id = r.reminder_task_id
          JOIN medication_plans p ON p.id = t.plan_id
          JOIN medicines m ON m.id = p.medicine_id
          JOIN medication_profiles pr ON pr.id = p.profile_id
          LEFT JOIN users u ON u.id = r.actor_id
        """;

    private RowMapper<RecordRow> recordMapper() {
        return (rs, index) -> new RecordRow(rs.getString("id"), rs.getString("reminder_task_id"),
            rs.getString("profile_id"), rs.getString("medicine_name"), rs.getString("action"),
            rs.getString("actor_name"), rs.getString("actor_role"), iso(rs.getTimestamp("actual_at")),
            rs.getString("note"), rs.getString("profile_name"));
    }

    public RecordRow findRecordView(String recordId) {
        return jdbc.query(RECORD_SQL + " WHERE r.id = ? AND r.voided_at IS NULL", recordMapper(), recordId).stream().findFirst().orElse(null);
    }

    /**
     * 某档案的全部服药记录，按发生时间倒序。
     *
     * 不分页：演示数据量下（一个档案几十条）分页只会让前端多一层解包，
     * 而这张表是"发生过什么"的事实清单，用户往往需要一次看到全貌。
     */
    public List<RecordRow> findRecords(String profileId) {
        return jdbc.query(RECORD_SQL + " WHERE p.care_pending=0 AND p.profile_id = ? AND r.voided_at IS NULL ORDER BY r.actual_at DESC, r.id DESC",
            recordMapper(), profileId);
    }

    /**
     * 把 JDBC 交回来的数字收成 Integer。
     *
     * schedule_rule 里的周期字段是 JSON，取出来经过 JSON_EXTRACT + CAST(... AS UNSIGNED)，
     * 在 MySQL 里的类型是 BIGINT —— JDBC 交回来的是 Long，直接强转 Integer 会抛 ClassCastException。
     * 它发生在遍历结果集的过程中，表现是整个接口 500，从错误信息看不出是哪一列的问题；
     * 而且列表和创建两条路都会走到，一处写错就同时坏两个接口。统一按 Number 收口。
     */
    private static Integer toInteger(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static String iso(Timestamp value) {
        // 库里的 DATETIME 存的是本地时间，因此输出不带时区后缀的 ISO-8601，
        // 浏览器按本地时间解析，不会发生整体偏移。
        return value == null ? null : value.toLocalDateTime().toString();
    }
}
