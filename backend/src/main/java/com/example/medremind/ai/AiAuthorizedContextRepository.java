package com.example.medremind.ai;

import com.example.medremind.service.CryptoService;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.domain.User;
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
 * - 只读取调用者被授权的档案数据，权限判定与业务模块一致（本人 / 照护授权）；
 * - 管理员不参与问答数据（管理员数据不发送给模型）；
 * - 只取"已审核"来源：已发布说明书、已生成的提醒与服药记录；
 * - 结果按 maxContextChars 截断，避免把过多数据交给模型。
 */
@Repository
public class AiAuthorizedContextRepository {
    private final JdbcTemplate jdbc;
    private final AiProperties properties;
    private final com.example.medremind.repository.PlanHistoryRepository history;
    private final com.example.medremind.service.MedicationProfileService profilePermissions;
    private final com.example.medremind.service.InteractionService interactions;
    private final CryptoService crypto;

    public AiAuthorizedContextRepository(JdbcTemplate jdbc, AiProperties properties, com.example.medremind.repository.PlanHistoryRepository history, com.example.medremind.service.MedicationProfileService profilePermissions, com.example.medremind.service.InteractionService interactions, CryptoService crypto) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.history=history;this.profilePermissions=profilePermissions;this.interactions=interactions;
        this.crypto=crypto;
    }

    public record ProfileView(String id, String displayName, String profileType) { }

    public record Citation(String sourceType, String sourceTitle, String sourceVersion,
                           String reviewerName, String institutionName, String excerpt, String sourceRefId) { }

    public record AuthorizedContext(ProfileView profile, String digest, List<Citation> citations, String reason) {
        public boolean hasData() { return digest != null && !digest.isBlank(); }
    }

    /** 页面模式只使用固定字段说明，档案 ID 仅用于校验，绝不推断默认本人档案。 */
    public AuthorizedContext pageHelp(User user, String id, AiDtos.HelpPage page) {
        boolean selected = id != null && !id.isBlank();
        if ((!selected && page == AiDtos.HelpPage.PROFILE) || (selected && !canAskAboutPage(user, id, page))) {
            return new AuthorizedContext(null, "", List.of(), "NOT_AUTHORIZED");
        }
        String guide = switch (page) {
            case HOME -> "页面：首页。首页展示本人档案与今日提醒，可从快捷入口查看服药记录、家庭照护、统计和消息。";
            case REMINDERS -> "页面：用药提醒。按状态和日期查看提醒。添加入口用于录入计划，服药日历用于按日期查看。";
            case REMINDER_DETAIL -> "页面：提醒详情。可核对计划时间和记录状态。只有用户在原页面确认操作才会写入记录。";
            case RECORDS -> "页面：服药记录。记录按日期展示，包括记录时间和操作类型，未记录不等于实际未服用。";
            case STATISTICS -> "页面：用药统计。选择起止日期查询统计和导出报告，起始日不能晚于结束日。";
            case CALENDAR -> "页面：服药周期。按月份、计划和日期查看安排。可用的计划管理操作取决于授权。";
            case CHANNELS -> "页面：提醒方式。可查看站内消息和日历订阅等渠道，外部渠道受设备与授权限制。";
            case PLANS -> "页面：调整计划。按计划查看时间点和周期，修改后需要在原页面保存。";
            case PLAN_LIST -> "页面：用药计划。可按状态筛选计划，展开查看详情。待核对草稿没有生效。库存补录时按药盒核对数量、单位和有效期。";
            case PLAN_HISTORY -> "页面：过往计划。可按状态或关键词查询历史计划。历史记录不代表当前仍在执行。";
            case PLAN_CODE -> "页面：核对用药计划。核对来源、目标档案和计划内容，确认接收后按所选设置处理提醒。";
            case AI -> "页面：智能问答。可切换有权访问的问答档案，切换不会更改本人档案和提醒。计划录入助手在右侧标签。";
            case ACCOUNT -> "页面：我的。可进入档案管理、消息中心、家庭与照护、设置和账号与安全。请勿在问答中输入密码或验证码。";
            case NOTIFICATIONS -> "页面：消息中心。可查看站内通知，从待处理消息进入对应业务页面核对。";
            case SETTINGS -> "页面：设置。预警设置需点保存。AI 问答悬浮球和自动播报是独立开关，立即生效。拖动悬浮球可调整位置。";
            case PROFILES -> "页面：用药档案。选择档案可查看其资料、计划与药品。切换查看不会改变本人提醒。草稿不算正式档案。";
            case PROFILE_CREATE -> "页面：新建用药档案。姓名必填，创建时自动生成标题。出生日期选填，填写时需完整。被照护型正式创建需要紧急联系人姓名和手机号，资料不全可先存草稿。";
            case MEDICINE -> "页面：药品资料。核对当前档案、药品名称及包装资料，扫码匹配结果需人工核对后保存。";
            case FAMILY -> "页面：家庭与照护。可发起或审批照护申请、选择档案和授权范围。代录和查看提醒需要相应授权。";
            case IDENTITY -> "页面：实名认证。请在认证表单内提交信息。不要在问答中提供姓名、证件号、照片或验证码。";
            case PLAN -> """
                页面：计划录入助手。先选本人或为家人代录，并选择对应档案。提交资料后核对草稿，再确认保存或发送。
                库存合计为每盒或每袋规格乘以盒数或袋数，按所选单位自动计算。例如每盒24片、2盒合计48片。
                每种药分别填写规格、单位、包装数量和药品有效期。库存可以暂时留空保存草稿，正式保存需补全。
                服药时间、间隔、起始日期和持续天数按已有资料填写。间隔1天表示每天，2天表示隔天。
                在原照护档案保存不会发送给家人。选择发送给本人后，对方核对接收后按所选设置启用提醒。
                """;
            case PROFILE -> """
                页面：用药档案详情。展示当前档案的信息。可用编辑入口和可修改字段取决于授权。
                出生日期按年月日填写，选填时可全部留空。身高单位厘米，体重单位千克，均为正数，最多两位小数。
                病史和过敏史按已知情况分别记录，留空表示尚未填写。紧急联系人仅用于联系，不是登录账号。
                点击保存才会提交修改。窗口不会自动填表、保存或修改提醒。
                """;
        };
        return new AuthorizedContext(null, guide, List.of(), null);
    }

    // 此处只决定能否查看静态操作说明。读取已保存资料仍使用原问答检索权限。
    private boolean canAskAboutPage(User user, String id, AiDtos.HelpPage page) {
        if (profilePermissions.hasPermission(user, id, "VIEW_PROFILE")) return true;
        return switch (page) {
            case PLAN -> profilePermissions.hasPermission(user, id, "ADD_OTC_REMINDER");
            case PLAN_LIST, REMINDERS, REMINDER_DETAIL, PLANS, CALENDAR, PLAN_HISTORY ->
                profilePermissions.hasPermission(user, id, "VIEW_REMINDERS");
            case RECORDS -> profilePermissions.hasPermission(user, id, "VIEW_MEDICATION_RECORDS");
            default -> false;
        };
    }

    public AuthorizedContext load(String userId, String requestedProfileId) {
        return load(userId, requestedProfileId, "");
    }

    public AuthorizedContext load(String userId, String requestedProfileId, String question) {
        List<ProfileView> allowed = accessibleProfiles(userId);

        ProfileView target = null;
        if (requestedProfileId != null && !requestedProfileId.isBlank()) {
            target = allowed.stream().filter(p -> p.id().equals(requestedProfileId)).findFirst().orElse(null);
            // 明确点名了别人的档案：直接判定越权，不返回任何资料
            if (target == null) return new AuthorizedContext(null, "", List.of(), "NOT_AUTHORIZED");
        } else {
            target = personalProfile(userId);
        }
        // 没有任何个人档案时仍然可以依据公共已审核资料（药品说明书）回答
        if (target!=null && (!profilePermissions.hasPermissionForUser(userId,target.id(),"VIEW_PROFILE")
                || !profilePermissions.hasPermissionForUser(userId,target.id(),"VIEW_REMINDERS")))
            return new AuthorizedContext(null,"",List.of(),"NOT_AUTHORIZED");
        return collect(target, question, target!=null &&
            profilePermissions.hasPermissionForUser(userId,target.id(),"VIEW_MEDICATION_RECORDS"));
    }

    public static boolean isHistoryQuestion(String question) {
        return question!=null && (java.util.regex.Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}").matcher(question).find()
            || List.of("历史","过往","以前","之前","过去","已停止","已结束","已删除","吃过","服用过","上次").stream().anyMatch(question::contains));
    }
    public AuthorizedContext loadHistorical(com.example.medremind.domain.User user,String requestedProfileId,String question) {
        var allowed=accessibleProfiles(user.getId());
        ProfileView target=requestedProfileId==null || requestedProfileId.isBlank()?personalProfile(user.getId()):allowed.stream().filter(p->p.id().equals(requestedProfileId)).findFirst().orElse(null);
        if(target==null)return new AuthorizedContext(null,"",List.of(),requestedProfileId==null?"NO_PROFILE":"NOT_AUTHORIZED");
        if(!profilePermissions.hasPermission(user,target.id(),"VIEW_PROFILE") || !profilePermissions.hasPermission(user,target.id(),"VIEW_REMINDERS"))return new AuthorizedContext(null,"",List.of(),"NOT_AUTHORIZED");
        boolean recordsAllowed=profilePermissions.hasPermission(user,target.id(),"VIEW_MEDICATION_RECORDS");
        boolean rawAllowed=profilePermissions.isOwnProfile(user, target.id()) &&
            question.matches("(?s).*(原文|原始资料|计划编号|来源).*");
        StringBuilder text=new StringBuilder("【历史用药计划】以下为历史事实，不代表当前应继续服药。最多列出5个匹配计划，未列出不代表不存在。\n");
        List<Citation> citations=new ArrayList<>();int max=Math.max(500,properties.getMaxContextChars());
        for(var p:history.forQuestion(target.id(),question)) {
            if(max-text.length()<180)break;
            String id=p.get("id").toString();
            StringBuilder item=new StringBuilder("计划编号："+id+"；药品："+p.get("medicineName")+"；状态："+p.get("statusLabel")+"；起止："+p.get("startDate")+"至"+p.get("endDate")+"；用法用量："+p.get("dosageText")+"；时刻："+p.get("times")+"；间隔天数："+p.get("intervalDays")+"；来源："+p.get("sourceLabel")+"；提供人："+Objects.toString(p.get("providerName"),"未记录")+"；机构："+Objects.toString(p.get("institutionName"),"未记录")+"；核对时间："+Objects.toString(p.get("confirmedAt"),"未记录"));
            if (rawAllowed) {
                String original=history.original((String)p.get("sourceId"));
                if(original.length()>260)original=original.substring(0,260)+"（原文节选）";
                item.append("；原始资料：").append(original);
            }
            if(recordsAllowed){var records=history.records(id,1);item.append("；服药记录总数：").append(records.get("total")).append("；最近记录节选：");
                ((List<Map<String,Object>>)records.get("items")).stream().limit(3).forEach(r->item.append(r.get("actualAt")).append(" ").append(r.get("action")).append("；"));
                item.append("记录是已登记事实，未登记不代表未服药。");
            }else item.append("；无服药记录查看权限，不提供记录明细。");
            if (recordsAllowed && question.matches("(?s).*(操作记录|操作留痕).*")) item.append("；操作留痕节选：").append(history.operations(id));
            String excerpt=item.toString();int remaining=Math.min(1100,max-text.length()-2);if(excerpt.length()>remaining)excerpt=excerpt.substring(0,remaining-10)+"（节选）";
            text.append(excerpt).append('\n');citations.add(new Citation("SYSTEM_NOTICE","历史用药计划 · "+p.get("medicineName"),p.get("statusLabel").toString(),Objects.toString(p.get("providerName"),""),Objects.toString(p.get("institutionName"),""),excerpt,id));
        }
        return citations.isEmpty()?new AuthorizedContext(target,"",List.of(),"NO_HISTORY"):new AuthorizedContext(target,text.toString(),citations,null);
    }

    private ProfileView personalProfile(String userId) {
        return jdbc.query("""
            SELECT id, display_name, profile_type FROM medication_profiles
             WHERE owner_user_id = ? AND status = 'ACTIVE'
             ORDER BY CASE WHEN profile_type='SELF' THEN 0 ELSE 1 END, id LIMIT 1
            """, mapper(), userId).stream().findFirst().orElse(null);
    }

    boolean canConsult(String userId, String profileId) {
        return accessibleProfiles(userId).stream().anyMatch(profile -> profile.id().equals(profileId));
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

        return new ArrayList<>(result.values());
    }

    private org.springframework.jdbc.core.RowMapper<ProfileView> mapper() {
        return (rs, index) -> new ProfileView(rs.getString("id"), rs.getString("display_name"), rs.getString("profile_type"));
    }

    private AuthorizedContext collect(ProfileView profile, String question, boolean showRecords) {
        List<Citation> citations = new ArrayList<>();
        StringBuilder digest = new StringBuilder();

        // 模型无须知道档案姓名，药品知识问题不附带整份个人安排。
        boolean knowledgeOnly = question.matches("(?s).*(说明书|成分|适用人群|不良反应|副作用|贮藏|储存).*")
            && !question.matches("(?s).*(我|档案|计划|提醒|正在|过敏|相互作用|同服|一起吃|合用|冲突).*");
        int leaflets = appendLeaflets(digest,citations,question);
        int personal = 0;
        if (profile != null && !knowledgeOnly) {
            if (question.matches(".*(病史|过敏|禁忌|注意事项).*")) personal += appendHealthProfile(digest, profile.id());
            personal += appendPlans(digest, profile.id());
            if (question.matches("(?s).*(来源|来自|开具|谁|提供者|机构).*"))
                personal += appendOrigins(digest, profile.id(), citations);
            personal += appendUpcoming(digest, profile.id(), showRecords);
            boolean asksInteraction = question.matches("(?s).*(相互作用|同服|一起吃|合用|过敏|冲突).*");
            String interactionDigest = asksInteraction ? interactions.digestForProfile(profile.id()) : "";
            if (asksInteraction && interactionDigest.isBlank()) {
                digest.append("本地资料未匹配到相关相互作用，不能据此判断安全，请向医生或药师核实。\n");
            }
            if (!interactionDigest.isBlank()) {
                digest.append(interactionDigest);
                personal += 1;
            }
        }

        String text = digest.toString().trim();
        int max = Math.max(500, properties.getMaxContextChars());
        if (text.length() > max) {
            text = text.substring(0, max) + "\n（资料过长已截断）";
        }
        if (personal == 0 && leaflets == 0) {
            return new AuthorizedContext(profile, "", citations, profile == null ? "NO_PROFILE" : "NO_DATA");
        }
        String included=text;
        citations.removeIf(c -> c.excerpt()!=null && !included.contains(c.excerpt()));
        return new AuthorizedContext(profile, text, citations, null);
    }

    /**
     * 逐日安排的窗口与条数上限。
     *
     * 上下文总上限只有 maxContextChars（默认 4000 字符），后面还排着说明书。
     * 窗口取 7 天是为了对齐任务的预生成窗口（长疗程预生成 7 天）；
     * 条数封顶是为了不让"药多、次多"的档案把说明书挤出去——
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
        String medical = crypto.decrypt(Objects.toString(rows.get(0).get("medical_history"), "")).trim();
        String allergy = crypto.decrypt(Objects.toString(rows.get(0).get("allergy_history"), "")).trim();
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
                   s.source_type,m.display_name
            FROM plan_origins o JOIN plan_imports s ON s.id=o.source_id
            JOIN medication_plans p ON p.id=o.plan_id JOIN medicines m ON m.id=p.medicine_id
            WHERE p.care_pending=0 AND p.profile_id=? AND p.status='ACTIVE' AND p.deleted_at IS NULL
            ORDER BY o.confirmed_at DESC LIMIT 6
            """,profileId);
        for(var row:rows) {
            String text="【计划来源】药品："+row.get("display_name")+"；提供者："+row.get("provided_name")
                +"；机构："+Objects.toString(row.get("institution_name"),"用户自主录入")+"；资料类型："+row.get("source_type")
                +"；核对时间："+row.get("confirmed_at");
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
                   pl.schedule_rule
              FROM medication_plans pl
              JOIN medicines m ON m.id = pl.medicine_id
             WHERE pl.care_pending=0 AND pl.paused_at IS NULL AND pl.reminder_enabled=TRUE AND pl.profile_id = ? AND pl.status = 'ACTIVE' AND pl.deleted_at IS NULL AND (pl.end_date IS NULL OR pl.end_date>=CURRENT_DATE)
             ORDER BY pl.start_date
             LIMIT 10
            """;
        List<String> lines = jdbc.query(sql, (rs, index) -> {
            StringBuilder line = new StringBuilder("- ").append(rs.getString("medicine_name"));
            String dosage = crypto.decrypt(rs.getString("dosage_text"));
            String frequency = rs.getString("frequency_text");
            var rule = schedule(rs.getString("schedule_rule"));
            String times = timesText(null, rule.path("times").isArray() ? rule.path("times").toString() : null);
            if (dosage != null && !dosage.isBlank()) line.append("：").append(dosage.trim());
            if (frequency != null && !frequency.isBlank()) line.append("，").append(frequency.trim());
            if (times != null) line.append("，每日时间点 ").append(times);
            line.append("，").append(planRangeText(rs.getDate("start_date"), rs.getDate("end_date")));
            long interval = rule.path("intervalDays").asLong();
            long duration = rule.path("durationDays").asLong();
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
    private int appendUpcoming(StringBuilder digest, String profileId, boolean showRecords) {
        LocalDate today = LocalDate.now();
        LocalDate until = today.plusDays(UPCOMING_DAYS);
        String sql = """
            SELECT t.scheduled_at, t.status, m.display_name AS medicine_name, pl.dosage_text
              FROM reminder_tasks t
              JOIN medication_plans pl ON pl.id = t.plan_id
              JOIN medicines m ON m.id = pl.medicine_id
             WHERE pl.care_pending=0 AND pl.status='ACTIVE' AND pl.deleted_at IS NULL AND pl.paused_at IS NULL AND pl.reminder_enabled=TRUE AND t.status<>'CANCELLED' AND pl.profile_id = ? AND t.scheduled_at >= ? AND t.scheduled_at < ?
             ORDER BY t.scheduled_at
             LIMIT %d
            """.formatted(UPCOMING_MAX_LINES + 1);
        List<String> all = jdbc.query(sql, (rs, index) -> {
            LocalDateTime at = rs.getTimestamp("scheduled_at").toLocalDateTime();
            String dosage = crypto.decrypt(rs.getString("dosage_text"));
            return "- " + at.toLocalDate() + dayLabel(today, at.toLocalDate()) + " "
                + at.toLocalTime().toString().substring(0, 5) + " "
                + rs.getString("medicine_name")
                + (dosage == null || dosage.isBlank() ? "" : "（" + dosage.trim() + "）")
                + (showRecords ? " 状态：" + statusLabel(rs.getString("status")) : "");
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
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private static com.fasterxml.jackson.databind.JsonNode schedule(String raw) {
        if (raw!=null && !raw.isBlank()) {
            try { return JSON.readTree(raw); }
            catch (com.fasterxml.jackson.core.JsonProcessingException ignored) { /* 旧计划无规则时不推断时刻 */ }
        }
        return JSON.createObjectNode();
    }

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

    private int appendLeaflets(StringBuilder digest, List<Citation> citations, String question) {
        // 说明书是管理员发布的公共已审核资料，不绑定个人档案
        String sql = """
            SELECT l.id, l.title, l.version_label, l.content, l.published_at, m.display_name AS medicine_name
              FROM medicine_leaflets l
              JOIN medicines m ON m.id = l.medicine_id
             WHERE l.status = 'PUBLISHED' AND m.status = 'PUBLISHED'
               AND l.id = (SELECT l2.id FROM medicine_leaflets l2
                           WHERE l2.medicine_id=l.medicine_id AND l2.status='PUBLISHED' AND (l2.published_at IS NULL OR l2.published_at<=CURRENT_TIMESTAMP)
                           ORDER BY l2.published_at DESC, l2.id DESC LIMIT 1)
               AND (l.published_at IS NULL OR l.published_at<=CURRENT_TIMESTAMP)
               AND (?='' OR LOCATE(NULLIF(m.generic_name,''),?)>0 OR LOCATE(NULLIF(m.display_name,''),?)>0
                    OR LOCATE(NULLIF(l.title,''),?)>0)
             ORDER BY CASE WHEN LOCATE(NULLIF(m.display_name,''),?)>0 THEN 0
                           WHEN LOCATE(NULLIF(m.generic_name,''),?)>0 THEN 1 ELSE 2 END,
                      l.published_at DESC, l.id DESC
             LIMIT 8
            """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql,question,question,question,question,question,question);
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
            case "GUARDIAN_OTC" -> "亲友／照护人代录的用药提醒";
            case "SELF_OTC" -> "本人添加的用药提醒";
            default -> sourceType;
        };
    }
}
