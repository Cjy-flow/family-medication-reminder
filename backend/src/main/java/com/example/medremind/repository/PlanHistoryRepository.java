package com.example.medremind.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.LocalDate;
import java.util.*;

/** Read-only plan snapshots. Every query is scoped to one authorized profile. */
@Repository
public class PlanHistoryRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public PlanHistoryRepository(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    private static final String PAST="(p.deleted_at IS NOT NULL OR p.status<>'ACTIVE' OR p.paused_at IS NOT NULL OR p.end_date<CURRENT_DATE)";
    private static final String SELECT="""
        SELECT p.id AS `id`,p.profile_id AS `profileId`,m.display_name AS `medicineName`,p.dosage_text AS `dosageText`,
               p.frequency_text AS `frequencyText`,p.start_date AS `startDate`,p.end_date AS `endDate`,
               p.status AS `status`,p.deleted_at AS `deletedAt`,p.paused_at AS `pausedAt`,
               p.reminder_enabled AS `reminderEnabled`,
               p.source_type AS `sourceType`,p.schedule_rule AS `scheduleRule`,
               COALESCE(o.provided_name,u.display_name) AS `providerName`,o.institution_name AS `institutionName`,
               o.source_id AS `sourceId`,o.confirmed_at AS `confirmedAt`
        FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id
        LEFT JOIN users u ON u.id=p.created_by LEFT JOIN plan_origins o ON o.plan_id=p.id
        """;
    /**
     * 计划列表与历史列表共用同一套筛选。
     * PLANS 是"我的用药计划"页要的全集（未删除，含未启用/暂停/结束/停止）；
     * 其余状态用于状态页签。过期的计划统一归 ENDED，避免"未启用"页签里躺着无法开启的过期计划。
     */
    private String filter(String status){return switch(status){
        case "PLANS" -> "p.deleted_at IS NULL";
        case "ACTIVE" -> "p.deleted_at IS NULL AND p.status='ACTIVE' AND p.paused_at IS NULL AND p.reminder_enabled=1 AND (p.end_date IS NULL OR p.end_date>=CURRENT_DATE)";
        case "DISABLED" -> "p.deleted_at IS NULL AND p.status='ACTIVE' AND p.paused_at IS NULL AND p.reminder_enabled=0 AND (p.end_date IS NULL OR p.end_date>=CURRENT_DATE)";
        case "ENDED" -> "p.deleted_at IS NULL AND p.status='ACTIVE' AND p.end_date<CURRENT_DATE";
        case "PAUSED" -> "p.deleted_at IS NULL AND p.status='ACTIVE' AND p.paused_at IS NOT NULL AND p.reminder_enabled=1 AND (p.end_date IS NULL OR p.end_date>=CURRENT_DATE)";
        case "STOPPED" -> "p.deleted_at IS NULL AND p.status<>'ACTIVE'";
        case "DELETED" -> "p.deleted_at IS NOT NULL";
        default -> PAST;
    };}
    public Map<String,Object> list(String profile,String status,String keyword,int page){
        String where=" WHERE p.profile_id=? AND "+filter(status)+" AND (?='' OR LOCATE(?,m.display_name)>0)";
        Long total=jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id"+where,Long.class,profile,keyword,keyword);
        var rows=jdbc.queryForList(SELECT+where+"""
             ORDER BY (p.deleted_at IS NOT NULL), (p.status<>'ACTIVE'),
                      (p.end_date IS NOT NULL AND p.end_date<CURRENT_DATE),
                      p.created_at DESC, p.id DESC LIMIT 20 OFFSET ?
            """,profile,keyword,keyword,(page-1)*20);
        return Map.of("items",rows.stream().map(this::normalize).toList(),"total",total==null?0:total,"page",page,"pageSize",20);
    }
    public String profileOf(String id){var rows=jdbc.queryForList("SELECT profile_id FROM medication_plans WHERE id=?",String.class,id);return rows.isEmpty()?null:rows.get(0);}
    public Map<String,Object> plan(String profile,String id){var rows=jdbc.queryForList(SELECT+" WHERE p.profile_id=? AND p.id=?",profile,id);return rows.isEmpty()?null:normalize(rows.get(0));}
    public List<Map<String,Object>> forQuestion(String profile,String question){
        var matcher=java.util.regex.Pattern.compile("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}").matcher(question);
        if(matcher.find()){var p=plan(profile,matcher.group());return p==null?List.of():List.of(p);}
        return jdbc.queryForList(SELECT+" WHERE p.profile_id=? AND "+PAST+" ORDER BY CASE WHEN LOCATE(m.display_name,?)>0 THEN 0 ELSE 1 END,COALESCE(p.deleted_at,p.end_date,p.created_at) DESC,p.id DESC LIMIT 5",profile,question).stream().map(this::normalize).toList();
    }
    public Map<String,Object> records(String planId,int page){
        Long total=jdbc.queryForObject("SELECT COUNT(*) FROM medication_records r JOIN reminder_tasks t ON t.id=r.reminder_task_id WHERE t.plan_id=?",Long.class,planId);
        var rows=jdbc.queryForList("""
            SELECT r.id AS `id`,r.action AS `action`,r.actual_at AS `actualAt`,r.note AS `note`,r.medicine_name AS `medicineName`,
                   t.scheduled_at AS `scheduledAt`,u.display_name AS `actorName`
            FROM medication_records r JOIN reminder_tasks t ON t.id=r.reminder_task_id
            LEFT JOIN users u ON u.id=r.actor_id WHERE t.plan_id=?
            ORDER BY r.actual_at DESC,r.created_at DESC,r.id DESC LIMIT 20 OFFSET ?
            """,planId,(page-1)*20);
        return Map.of("items",rows.stream().map(r->fields(r,"id","action","actualAt","note","medicineName","scheduledAt","actorName")).toList(),"total",total==null?0:total,"page",page,"pageSize",20);
    }
    public List<Map<String,Object>> operations(String id){return jdbc.queryForList("SELECT l.action,l.created_at AS `createdAt`,u.display_name AS `actorName` FROM audit_logs l LEFT JOIN users u ON u.id=l.actor_id WHERE l.resource_id=? ORDER BY l.created_at DESC LIMIT 5",id);}
    public String original(String source){if(source==null)return "暂无关联原始资料";var rows=jdbc.queryForList("SELECT original_text FROM plan_imports WHERE id=?",String.class,source);return rows.isEmpty()?"暂无关联原始资料":rows.get(0);}
    private Map<String,Object> fields(Map<String,Object> row,String... names){Map<String,Object> value=new LinkedHashMap<>();for(String name:names)value.put(name,row.get(name));return value;}
    /** MySQL 的 TINYINT(1) 可能映射成 Integer，H2 可能映射成 Boolean；统一成布尔语义 */
    private static boolean enabledOf(Object value){
        if(value==null)return true;
        if(value instanceof Boolean bool)return bool;
        if(value instanceof Number number)return number.intValue()!=0;
        String text=String.valueOf(value);
        return !("0".equals(text)||"false".equalsIgnoreCase(text));
    }
    private Map<String,Object> normalize(Map<String,Object> row){
        Map<String,Object> value=fields(row,"id","profileId","medicineName","dosageText","frequencyText","startDate","endDate","status","deletedAt","pausedAt","sourceType","providerName","institutionName","sourceId","confirmedAt");Object raw=row.get("scheduleRule");
        try{String text=raw instanceof byte[] b?new String(b,java.nio.charset.StandardCharsets.UTF_8):Objects.toString(raw,"{}");var rule=json.readTree(text);
            value.put("times",rule.path("times").isArray()?json.convertValue(rule.path("times"),List.class):List.of());
            value.put("intervalDays",rule.path("intervalDays").asInt(1));value.put("durationDays",rule.path("durationDays").asInt(0));
        }catch(Exception ignored){value.put("times",List.of());value.put("intervalDays",1);value.put("durationDays",0);}
        boolean reminderEnabled=enabledOf(row.get("reminderEnabled"));
        value.put("reminderEnabled",reminderEnabled);
        boolean ended=value.get("endDate")!=null&&LocalDate.parse(value.get("endDate").toString()).isBefore(LocalDate.now());
        // 过期优先判定为"已结束"：未启用但已过疗程的计划不能再开启，留在"未启用"页签里只会误导
        String state=value.get("deletedAt")!=null?"DELETED":!"ACTIVE".equals(value.get("status"))?"STOPPED":
            ended?"ENDED":
            !reminderEnabled?"DISABLED":
            value.get("pausedAt")!=null?"PAUSED":"ACTIVE";
        value.put("historyStatus",state);value.put("statusLabel",switch(state){case "DELETED"->"已删除（保留历史）";case "STOPPED"->"已停止";case "ENDED"->"已结束";case "DISABLED"->"未启用提醒";case "PAUSED"->"已暂停（可恢复）";default->"提醒中";});
        value.put("sourceLabel",switch(Objects.toString(value.get("sourceType"),"")){case "SELF_OTC"->"本人录入的非处方药计划";case "GUARDIAN_OTC"->"亲友／照护人代录的非处方药计划";case "DOCTOR_PRESCRIPTION"->"医生医嘱计划";case "SPECIAL_PROOF"->"证明审核计划";default->"历史录入计划";});
        return value;
    }
}
