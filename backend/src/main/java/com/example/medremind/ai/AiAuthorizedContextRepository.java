package com.example.medremind.ai;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 授权数据检索（只读）。
 *
 * 安全约定：
 * - 只读取调用者被授权的档案数据，权限判定与业务模块一致（本人 / 照护授权 / 有效医患关系）；
 * - 管理员不参与问答数据（管理员数据不发送给模型）；
 * - 只取"已审核"来源：已审核医嘱版本、已发布说明书、已生成的提醒与服药记录；
 * - 结果按 maxContextChars 截断，避免把过多数据交给模型。
 */
@Repository
public class AiAuthorizedContextRepository {
    private final JdbcTemplate jdbc;
    private final AiProperties properties;
    private final com.example.medremind.repository.PlanHistoryRepository history;
    private final com.example.medremind.service.MedicationProfileService profilePermissions;
    private final com.example.medremind.service.InteractionService interactions;

    public AiAuthorizedContextRepository(JdbcTemplate jdbc, AiProperties properties, com.example.medremind.repository.PlanHistoryRepository history, com.example.medremind.service.MedicationProfileService profilePermissions, com.example.medremind.service.InteractionService interactions) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.history=history;this.profilePermissions=profilePermissions;this.interactions=interactions;
    }

    public record ProfileView(String id, String displayName, String profileType) { }

    public record Citation(String sourceType, String sourceTitle, String sourceVersion,
                           String reviewerName, String institutionName, String excerpt, String sourceRefId) { }

    public record AuthorizedContext(ProfileView profile, String digest, List<Citation> citations, String reason) {
        public boolean hasData() { return digest != null && !digest.isBlank(); }
    }

    public AuthorizedContext load(String userId, String requestedProfileId) {
        List<ProfileView> allowed = accessibleProfiles(userId);

        ProfileView target = null;
        if (requestedProfileId != null && !requestedProfileId.isBlank()) {
            target = allowed.stream().filter(p -> p.id().equals(requestedProfileId)).findFirst().orElse(null);
            // 明确点名了别人的档案：直接判定越权，不返回任何资料
            if (target == null) return new AuthorizedContext(null, "", List.of(), "NOT_AUTHORIZED");
        } else if (!allowed.isEmpty()) {
            target = allowed.get(0);
        }
        // 没有任何个人档案时仍然可以依据公共已审核资料（药品说明书）回答
        return collect(target);
    }

    public static boolean isHistoryQuestion(String question) {
        return question!=null && (java.util.regex.Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}").matcher(question).find()
            || List.of("历史","过往","以前","之前","过去","已停止","已结束","已删除","吃过","服用过","上次").stream().anyMatch(question::contains));
    }
    public AuthorizedContext loadHistorical(com.example.medremind.domain.User user,String requestedProfileId,String question) {
        var allowed=accessibleProfiles(user.getId());
        ProfileView target=requestedProfileId==null || requestedProfileId.isBlank()?allowed.stream().findFirst().orElse(null):allowed.stream().filter(p->p.id().equals(requestedProfileId)).findFirst().orElse(null);
        if(target==null)return new AuthorizedContext(null,"",List.of(),requestedProfileId==null?"NO_PROFILE":"NOT_AUTHORIZED");
        if(!profilePermissions.hasPermission(user,target.id(),"VIEW_PROFILE") || !profilePermissions.hasPermission(user,target.id(),"VIEW_REMINDERS"))return new AuthorizedContext(null,"",List.of(),"NOT_AUTHORIZED");
        boolean recordsAllowed=profilePermissions.hasPermission(user,target.id(),"VIEW_MEDICATION_RECORDS");
        StringBuilder text=new StringBuilder("【历史用药计划】档案："+target.displayName()+"。以下为历史事实，不代表当前应继续服药。最多列出5个匹配计划，未列出不代表不存在。\n");
        List<Citation> citations=new ArrayList<>();int max=Math.max(500,properties.getMaxContextChars());
        for(var p:history.forQuestion(target.id(),question)) {
            if(max-text.length()<180)break;
            String id=p.get("id").toString();
            StringBuilder item=new StringBuilder("计划编号："+id+"；药品："+p.get("medicineName")+"；状态："+p.get("statusLabel")+"；起止："+p.get("startDate")+"至"+p.get("endDate")+"；用法用量："+p.get("dosageText")+"；时刻："+p.get("times")+"；间隔天数："+p.get("intervalDays")+"；来源："+p.get("sourceLabel")+"；提供人："+Objects.toString(p.get("providerName"),"未记录")+"；机构："+Objects.toString(p.get("institutionName"),"未记录")+"；核对时间："+Objects.toString(p.get("confirmedAt"),"未记录"));
            String original=history.original((String)p.get("sourceId"));if(original.length()>260)original=original.substring(0,260)+"（原文节选）";
            item.append("；原始资料：").append(original);
            if(recordsAllowed){var records=history.records(id,1);item.append("；服药记录总数：").append(records.get("total")).append("；最近记录节选：");
                ((List<Map<String,Object>>)records.get("items")).stream().limit(3).forEach(r->item.append(r.get("actualAt")).append(" ").append(r.get("action")).append("；"));
                item.append("记录是已登记事实，未登记不代表未服药。");
            }else item.append("；无服药记录查看权限，不提供记录明细。");
            item.append("；操作留痕节选：").append(history.operations(id));
            String excerpt=item.toString();int remaining=Math.min(1100,max-text.length()-2);if(excerpt.length()>remaining)excerpt=excerpt.substring(0,remaining-10)+"（节选）";
            text.append(excerpt).append('\n');citations.add(new Citation("SYSTEM_NOTICE","历史用药计划 · "+p.get("medicineName"),p.get("statusLabel").toString(),Objects.toString(p.get("providerName"),""),Objects.toString(p.get("institutionName"),""),excerpt,id));
        }
        return citations.isEmpty()?new AuthorizedContext(target,"",List.of(),"NO_HISTORY"):new AuthorizedContext(target,text.toString(),citations,null);
    }

    private List<ProfileView> accessibleProfiles(String userId) {
        Map<String, ProfileView> result = new LinkedHashMap<>();
        String asOwner = """
            SELECT id, display_name, profile_type
              FROM medication_profiles
             WHERE status = 'ACTIVE' AND (owner_user_id = ? OR primary_contact_user_id = ?)
            """;
        jdbc.query(asOwner, mapper(), userId, userId).forEach(p -> result.put(p.id(), p));

        String asFamily = """
            SELECT DISTINCT p.id, p.display_name, p.profile_type
              FROM medication_profiles p
              JOIN family_relations fr ON fr.profile_id = p.id AND fr.status = 'ACTIVE' AND fr.related_user_id = ?
              JOIN care_authorizations ca ON ca.family_relation_id = fr.id AND ca.revoked_at IS NULL
                AND (ca.expires_at IS NULL OR ca.expires_at > NOW())
             WHERE p.status = 'ACTIVE' AND ca.permission_code IN ('VIEW_PROFILE', 'VIEW_REMINDERS')
             GROUP BY p.id, p.display_name, p.profile_type
             HAVING COUNT(DISTINCT ca.permission_code) = 2
            """;
        jdbc.query(asFamily, mapper(), userId).forEach(p -> result.put(p.id(), p));

        String asDoctor = """
            SELECT DISTINCT p.id, p.display_name, p.profile_type
              FROM medication_profiles p
              JOIN patient_doctor_relations pdr ON pdr.profile_id = p.id AND pdr.status = 'ACTIVE'
              JOIN doctor_profiles dp ON dp.id = pdr.doctor_id AND dp.user_id = ? AND dp.status = 'APPROVED'
             WHERE p.status = 'ACTIVE'
               AND (pdr.start_at IS NULL OR pdr.start_at <= NOW()) AND (pdr.end_at IS NULL OR pdr.end_at > NOW())
               AND (dp.valid_from IS NULL OR dp.valid_from <= CURRENT_DATE) AND (dp.valid_to IS NULL OR dp.valid_to >= CURRENT_DATE)
            """;
        jdbc.query(asDoctor, mapper(), userId).forEach(p -> result.put(p.id(), p));

        return new ArrayList<>(result.values());
    }

    private org.springframework.jdbc.core.RowMapper<ProfileView> mapper() {
        return (rs, index) -> new ProfileView(rs.getString("id"), rs.getString("display_name"), rs.getString("profile_type"));
    }

    private AuthorizedContext collect(ProfileView profile) {
        List<Citation> citations = new ArrayList<>();
        StringBuilder digest = new StringBuilder();

        if (profile != null) {
            digest.append("【用药档案】").append(profile.displayName()).append("（")
                  .append(switch (profile.profileType()) {
                      case "SELF" -> "本人型";
                      case "DEPENDENT" -> "被照护型";
                      case "MIXED" -> "混合型";
                      default -> profile.profileType();
                  }).append("）\n");
        }

        int personal = 0;
        if (profile != null) {
            personal += appendHealthProfile(digest, profile.id());
            personal += appendPlans(digest, profile.id());
            personal += appendOrigins(digest, profile.id(), citations);
            personal += appendUpcoming(digest, profile.id());
            personal += appendPrescriptions(digest, profile.id(), citations);
            String interactionDigest = interactions.digestForProfile(profile.id());
            if (!interactionDigest.isBlank()) {
                digest.append(interactionDigest);
                personal += 1;
            }
        }
        int leaflets = appendLeaflets(digest, citations);

        String text = digest.toString().trim();
        int max = Math.max(500, properties.getMaxContextChars());
        if (text.length() > max) {
            text = text.substring(0, max) + "\n（资料过长已截断）";
        }
        if (personal == 0 && leaflets == 0) {
            return new AuthorizedContext(profile, "", citations, profile == null ? "NO_PROFILE" : "NO_DATA");
        }
        return new AuthorizedContext(profile, text, citations, null);
    }

    /**
     * 逐日安排的窗口与条数上限。
     *
     * 上下文总上限只有 maxContextChars（默认 4000 字符），后面还排着医嘱与说明书。
     * 窗口取 7 天是为了对齐任务的预生成窗口（长疗程预生成 7 天）；
     * 条数封顶是为了不让"药多、次多"的档案把医嘱和说明书挤出去——
     * 超出部分交给计划块回答（计划里有起止日期与每日时间点，足以推算）。
     */
    /**
     * 病史与过敏史。
     *
     * 这是用户自填文本，不是诊断结论：上下文里必须标明来源，模型只能据此提示"与过敏史冲突"，
     * 不能据此推断病情或调整用药。过敏史同时被 InteractionService 用于命中药品过敏原。
     */
    private int appendHealthProfile(StringBuilder digest, String profileId) {
        var rows = jdbc.queryForList(
            "SELECT medical_history, allergy_history FROM medication_profiles WHERE id = ?", profileId);
        if (rows.isEmpty()) return 0;
        String medical = Objects.toString(rows.get(0).get("medical_history"), "").trim();
        String allergy = Objects.toString(rows.get(0).get("allergy_history"), "").trim();
        if (medical.isEmpty() && allergy.isEmpty()) return 0;
        digest.append("【病史与过敏史（用户自填，需与医生核对）】病史：")
              .append(medical.isEmpty() ? "未填写" : medical)
              .append("；过敏史：").append(allergy.isEmpty() ? "未填写" : allergy).append('\n');
        return 1;
    }

    private static final int UPCOMING_DAYS = 7;
    private int appendOrigins(StringBuilder digest, String profileId, List<Citation> citations) {
        var rows=jdbc.queryForList("""
            SELECT o.plan_id,o.source_id,o.provided_name,o.institution_name,o.confirmed_at,
                   s.source_type,s.original_text,m.display_name
            FROM plan_origins o JOIN plan_imports s ON s.id=o.source_id
            JOIN medication_plans p ON p.id=o.plan_id JOIN medicines m ON m.id=p.medicine_id
            WHERE p.profile_id=? AND p.status='ACTIVE' AND p.deleted_at IS NULL
            ORDER BY o.confirmed_at DESC LIMIT 6
            """,profileId);
        for(var row:rows) {
            String operations=jdbc.queryForList("SELECT l.action,l.created_at,u.display_name FROM audit_logs l LEFT JOIN users u ON u.id=l.actor_id WHERE l.resource_id=? ORDER BY l.created_at DESC LIMIT 3",row.get("plan_id")).stream()
                .map(op->Objects.toString(op.get("display_name"),"历史操作者")+" "+op.get("action")+" "+op.get("created_at")).collect(java.util.stream.Collectors.joining("；"));
            String text="【计划来源】药品："+row.get("display_name")+"；提供者："+row.get("provided_name")
                +"；机构："+Objects.toString(row.get("institution_name"),"用户自主录入")+"；资料类型："+row.get("source_type")
                +"；核对时间："+row.get("confirmed_at")+"；操作留痕："+operations+"；原始资料："+row.get("original_text");
            if(text.length()>700) text=text.substring(0,700);
            digest.append(text).append('\n');
            citations.add(new Citation("SYSTEM_NOTICE","用药计划来源 · "+row.get("display_name"),"人工核对记录",
                row.get("provided_name").toString(),Objects.toString(row.get("institution_name"),""),text,row.get("source_id").toString()));
        }
        return rows.size();
    }
    private static final int UPCOMING_MAX_LINES = 30;

    /**
     * 用药计划（计划级）：回答"哪天、吃什么、怎么吃"。
     *
     * 为什么不能只给当天提醒：逐日实例只覆盖已经生成的那几天，
     * 于是"明天吃什么""这个疗程到几号"这类**在计划范围内**的问题一个都答不出来——
     * 用户问的是计划，系统却回"资料中没有相关信息"。
     * 那不是模型能力问题，是资料给少了：计划本身就有起止日期、每日时间点与单次剂量。
     */
    private int appendPlans(StringBuilder digest, String profileId) {
        String sql = """
            SELECT m.display_name AS medicine_name, pl.dosage_text, pl.frequency_text,
                   pl.start_date, pl.end_date, pl.source_type,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(pl.schedule_rule, '$.intervalDays')) AS UNSIGNED) AS interval_days,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(pl.schedule_rule, '$.durationDays')) AS UNSIGNED) AS duration_days,
                   JSON_UNQUOTE(JSON_EXTRACT(pl.schedule_rule, '$.times')) AS times_json,
                   (SELECT GROUP_CONCAT(DISTINCT DATE_FORMAT(t.scheduled_at, '%H:%i')
                                        ORDER BY DATE_FORMAT(t.scheduled_at, '%H:%i'))
                      FROM reminder_tasks t
                     WHERE t.plan_id = pl.id AND t.status <> 'CANCELLED') AS times_text
              FROM medication_plans pl
              JOIN medicines m ON m.id = pl.medicine_id
             WHERE pl.profile_id = ? AND pl.status = 'ACTIVE' AND pl.deleted_at IS NULL AND (pl.end_date IS NULL OR pl.end_date>=CURRENT_DATE)
             ORDER BY pl.start_date
             LIMIT 10
            """;
        List<String> lines = jdbc.query(sql, (rs, index) -> {
            StringBuilder line = new StringBuilder("- ").append(rs.getString("medicine_name"));
            String dosage = rs.getString("dosage_text");
            String frequency = rs.getString("frequency_text");
            String times = timesText(rs.getString("times_text"), rs.getString("times_json"));
            if (dosage != null && !dosage.isBlank()) line.append("：").append(dosage.trim());
            if (frequency != null && !frequency.isBlank()) line.append("，").append(frequency.trim());
            if (times != null) line.append("，每日时间点 ").append(times);
            line.append("，").append(planRangeText(rs.getDate("start_date"), rs.getDate("end_date")));
            long interval = rs.getLong("interval_days");
            long duration = rs.getLong("duration_days");
            if (interval > 1) line.append("，每 ").append(interval).append(" 天服一次");
            if (duration > 0) line.append("，共 ").append(duration).append(" 天");
            line.append("，来源：").append(sourceLabel(rs.getString("source_type")));
            return line.toString();
        }, profileId);

        digest.append("【用药计划（正在执行的）】").append(lines.isEmpty() ? "无" : lines.size() + " 条").append("\n");
        lines.forEach(line -> digest.append(line).append("\n"));
        return lines.size();
    }

    /**
     * 近 7 天的逐日安排：回答"具体哪一天、几点、什么状态"。
     *
     * 每条都带日期前缀，并给今天/明天/后天一个词：原来固定只取当天、只印 HH:mm，
     * 一旦放开窗口，模型就分不清今天与明天。
     * 边界用 Java 算而不是 SQL 里的 CURDATE()：同一段文本里的"今天"必须和查询用的是同一个日期。
     */
    private int appendUpcoming(StringBuilder digest, String profileId) {
        LocalDate today = LocalDate.now();
        LocalDate until = today.plusDays(UPCOMING_DAYS);
        String sql = """
            SELECT t.scheduled_at, t.status, m.display_name AS medicine_name, pl.dosage_text
              FROM reminder_tasks t
              JOIN medication_plans pl ON pl.id = t.plan_id
              JOIN medicines m ON m.id = pl.medicine_id
             WHERE pl.profile_id = ? AND t.scheduled_at >= ? AND t.scheduled_at < ?
             ORDER BY t.scheduled_at
             LIMIT %d
            """.formatted(UPCOMING_MAX_LINES + 1);
        List<String> all = jdbc.query(sql, (rs, index) -> {
            LocalDateTime at = rs.getTimestamp("scheduled_at").toLocalDateTime();
            String dosage = rs.getString("dosage_text");
            return "- " + at.toLocalDate() + dayLabel(today, at.toLocalDate()) + " "
                + at.toLocalTime().toString().substring(0, 5) + " "
                + rs.getString("medicine_name")
                + (dosage == null || dosage.isBlank() ? "" : "（" + dosage.trim() + "）")
                + " 状态：" + statusLabel(rs.getString("status"));
        }, profileId, Timestamp.valueOf(today.atStartOfDay()), Timestamp.valueOf(until.atStartOfDay()));

        boolean truncated = all.size() > UPCOMING_MAX_LINES;
        List<String> lines = truncated ? all.subList(0, UPCOMING_MAX_LINES) : all;
        digest.append("【近 ").append(UPCOMING_DAYS).append(" 天用药安排（")
              .append(today).append(" 至 ").append(until.minusDays(1)).append("，含今天）】")
              .append(lines.isEmpty() ? "无" : lines.size() + " 条").append("\n");
        lines.forEach(line -> digest.append(line).append("\n"));
        if (truncated) {
            digest.append("（仅列出前 ").append(UPCOMING_MAX_LINES).append(" 条，其余日期按上方「用药计划」执行）\n");
        }
        return lines.size();
    }

    /** 今天/明天/后天各给一个词：只印日期串，模型仍可能把"明天"当成"今天" */ 
    private static String dayLabel(LocalDate today, LocalDate date) {
        return switch ((int) ChronoUnit.DAYS.between(today, date)) {
            case 0 -> "（今天）";
            case 1 -> "（明天）";
            case 2 -> "（后天）";
            default -> "";
        };
    }

    private static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "PENDING" -> "待服用";
            case "COMPLETED" -> "已服用";
            case "MISSED" -> "漏服";
            case "SKIPPED" -> "已跳过";
            case "POSTPONED" -> "已延后";
            default -> "已取消";
        };
    }

    /**
     * 每日时间点优先用任务反推（项目里读计划时间的既有做法：旧数据的 schedule_rule.times 可能是空的），
     * 取不到才退回原始 JSON 数组——那里只去壳，不做完整解析。
     */
    private static String timesText(String derived, String rawJson) {
        if (derived != null && !derived.isBlank()) return derived;
        if (rawJson == null || rawJson.isBlank()) return null;
        String cleaned = rawJson.replaceAll("[\\[\\]\"]", "").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String planRangeText(java.sql.Date start, java.sql.Date end) {
        if (start == null) return "起止日期未设置";
        String from = start.toLocalDate().toString();
        return end == null ? from + " 起（长期）" : from + " 至 " + end.toLocalDate();
    }

    private int appendPrescriptions(StringBuilder digest, String profileId, List<Citation> citations) {
        String sql = """
            SELECT pr.id AS prescription_id, pr.status, v.version_number, v.dosage_text, v.frequency_text, v.notes,
                   m.display_name AS medicine_name, dp.real_name AS doctor_name, i.name AS institution_name,
                   r.decision, dr.real_name AS reviewer_name
              FROM prescriptions pr
              JOIN prescription_versions v ON v.id = pr.current_version_id
              JOIN medicines m ON m.id = v.medicine_id
              JOIN doctor_profiles dp ON dp.id = pr.doctor_id
              JOIN medical_institutions i ON i.id = pr.institution_id
              LEFT JOIN prescription_reviews r ON r.prescription_version_id = v.id
              LEFT JOIN doctor_profiles dr ON dr.id = r.reviewer_doctor_id
             WHERE pr.profile_id = ? AND pr.status IN ('APPROVED', 'ACTIVE', 'PENDING_EFFECTIVE')
             ORDER BY pr.created_at DESC
            """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql, profileId);

        digest.append("【已审核医嘱】").append(rows.isEmpty() ? "无" : rows.size() + " 条").append("\n");
        for (Map<String, Object> row : rows) {
            String medicine = String.valueOf(row.get("medicine_name"));
            String dosage = Objects.toString(row.get("dosage_text"), "");
            String frequency = Objects.toString(row.get("frequency_text"), "");
            digest.append("- ").append(medicine).append("：").append(dosage).append("，").append(frequency)
                  .append("（").append(row.get("doctor_name")).append(" · ").append(row.get("institution_name"))
                  .append("，版本 v").append(row.get("version_number")).append("）\n");
            if (row.get("notes") != null) digest.append("  说明：").append(row.get("notes")).append("\n");
            citations.add(new Citation(
                "PRESCRIPTION",
                "医嘱 " + row.get("prescription_id") + "（" + row.get("doctor_name") + "）",
                "v" + row.get("version_number"),
                row.get("reviewer_name") == null ? null : String.valueOf(row.get("reviewer_name")),
                String.valueOf(row.get("institution_name")),
                dosage + "，" + frequency,
                String.valueOf(row.get("prescription_id"))));
        }
        return rows.size();
    }

    private int appendLeaflets(StringBuilder digest, List<Citation> citations) {
        // 说明书是管理员发布的公共已审核资料，不绑定个人档案
        String sql = """
            SELECT l.id, l.title, l.version_label, l.content, l.published_at, m.display_name AS medicine_name
              FROM medicine_leaflets l
              JOIN medicines m ON m.id = l.medicine_id
             WHERE l.status = 'PUBLISHED' AND m.status = 'PUBLISHED'
             ORDER BY l.published_at DESC
             LIMIT 5
            """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql);
        if (rows.isEmpty()) return 0;

        digest.append("【已发布药品说明书摘要】\n");
        for (Map<String, Object> row : rows) {
            String content = Objects.toString(row.get("content"), "");
            String excerpt = content.length() > 300 ? content.substring(0, 300) + "…" : content;
            digest.append("- ").append(row.get("title")).append("（").append(row.get("version_label")).append("）\n  ")
                  .append(excerpt).append("\n");
            citations.add(new Citation(
                "LEAFLET",
                String.valueOf(row.get("title")),
                String.valueOf(row.get("version_label")),
                null,
                null,
                excerpt,
                String.valueOf(row.get("id"))));
        }
        return rows.size();
    }

    private String sourceLabel(String sourceType) {
        return switch (sourceType == null ? "" : sourceType) {
            case "DOCTOR_PRESCRIPTION" -> "医生医嘱";
            case "SPECIAL_PROOF" -> "特殊药品证明复核";
            case "GUARDIAN_OTC" -> "亲友／照护人代录的 OTC 提醒";
            case "SELF_OTC" -> "本人添加的 OTC 提醒";
            default -> sourceType;
        };
    }
}
