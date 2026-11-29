package com.example.medremind.service;

import com.example.medremind.ai.PlanExtractionClient;
import com.example.medremind.domain.User;
import com.example.medremind.dto.PlanImportDtos;
import com.example.medremind.dto.PlanImportDtos.*;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.ReminderRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.time.*;
import java.sql.Timestamp;
import java.security.SecureRandom;
import java.util.*;

@Service
public class PlanImportService {
    private final JdbcTemplate jdbc;
    private final MedicationProfileService profiles;
    private final ReminderRepository reminders;
    private final PlanExtractionClient extraction;
    private final ObjectMapper json;
    private final AuditService audit;
    private static final SecureRandom RANDOM=new SecureRandom();
    public PlanImportService(JdbcTemplate jdbc, MedicationProfileService profiles, ReminderRepository reminders,
                             PlanExtractionClient extraction, ObjectMapper json, AuditService audit) {
        this.jdbc=jdbc; this.profiles=profiles; this.reminders=reminders; this.extraction=extraction; this.json=json; this.audit=audit;
    }
    private BusinessException invalid(String message) { return new BusinessException("INVALID_PLAN_INPUT",message,HttpStatus.BAD_REQUEST); }
    private BusinessException missing() { return new BusinessException("SOURCE_NOT_FOUND","资料不存在、已失效或无权访问",HttpStatus.NOT_FOUND); }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); } }
    private <T> T decode(String value, Class<T> type) { try { return json.readValue(value,type); } catch(Exception e) { throw new IllegalStateException(e); } }

    public record Doctor(String id, String name, String institutionId, String institutionName) { }
    public Doctor requireDoctor(User user) { return requireDoctor(user.getId()); }
    private Doctor requireDoctor(String userId) {
        var rows=jdbc.query("""
            SELECT d.id,d.real_name,b.institution_id,i.name FROM doctor_profiles d
            JOIN users u ON u.id=d.user_id AND u.status='ACTIVE' AND u.closed_at IS NULL
            JOIN user_roles ur ON ur.user_id=u.id AND ur.role_code='DOCTOR'
            JOIN doctor_institution_bindings b ON b.doctor_id=d.id AND b.is_primary=TRUE AND b.status='APPROVED'
            JOIN medical_institutions i ON i.id=b.institution_id AND i.status='ACTIVE'
            WHERE d.user_id=? AND d.status='APPROVED'
              AND d.valid_from<=CURRENT_DATE AND d.valid_to>=CURRENT_DATE
              AND (b.valid_from IS NULL OR b.valid_from<=CURRENT_DATE)
              AND (b.valid_to IS NULL OR b.valid_to>=CURRENT_DATE)
            """,(rs,n)->new Doctor(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),userId);
        if(rows.size()!=1) throw new BusinessException("DOCTOR_NOT_EFFECTIVE","请先完成医生认证并绑定唯一有效医院或诊所",HttpStatus.FORBIDDEN);
        return rows.get(0);
    }
    public record ImageValue(byte[] bytes, String mime) { }
    public ImageValue readImage(MultipartFile file) {
        if(file==null || file.isEmpty() || file.getSize()>6*1024*1024) throw invalid("请选择不超过6MB的JPG、PNG或WEBP图片");
        try {
            byte[] b=file.getBytes(); String mime=null;
            if(b.length>=12 && b[0]==(byte)0xff && b[1]==(byte)0xd8 && b[2]==(byte)0xff) mime="image/jpeg";
            else if(b.length>=8 && Arrays.equals(Arrays.copyOf(b,8),new byte[]{(byte)137,80,78,71,13,10,26,10})) mime="image/png";
            else if(b.length>=12 && new String(b,0,4,java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")
                && new String(b,8,4,java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP")) mime="image/webp";
            if(mime==null) throw invalid("图片格式不支持，请使用JPG、PNG或WEBP");
            return new ImageValue(b,mime);
        } catch(java.io.IOException e) { throw invalid("图片读取失败"); }
    }
    /** Network request deliberately happens before opening a database write transaction. */
    public Draft extract(User user, String profileId, boolean doctorMode, boolean familyMode, String sourceType, String text, MultipartFile file, boolean consent) {
        checkPurpose(user,profileId,doctorMode,familyMode);
        if(!consent) throw invalid("请确认允许将本次资料发送到配置的外部模型进行识别");
        if(!Set.of("VOICE","LONG_TEXT","DRUG_PACKAGE","PAPER","SCREENSHOT").contains(sourceType)) throw invalid("请选择有效资料类型");
        text=text==null?"":text.trim();
        if(text.length()>12000 || (file==null && text.isEmpty())) throw invalid("请输入不超过12000字的资料，或上传图片");
        Integer recent=jdbc.queryForObject("SELECT COUNT(*) FROM plan_imports WHERE owner_id=? AND created_at>?",Integer.class,user.getId(),Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        if(recent!=null && recent>=30) throw new BusinessException("IMPORT_LIMIT","本小时识别次数已达上限，请稍后再试",HttpStatus.TOO_MANY_REQUESTS);
        ImageValue image=file==null?null:readImage(file);
        var result=extraction.extract(text,image==null?null:image.bytes(),image==null?null:image.mime());
        String original=result.originalText();
        if(image!=null && !text.isEmpty()) original="补充说明："+text+"\n识别原文："+original;
        return saveDraft(user,doctorMode || familyMode?null:profileId,doctorMode?"DOCTOR":familyMode?"FAMILY_OTC":"USER",sourceType,original,image,result.candidates(),result.model());
    }
    public Draft manual(User user, ManualRequest req) {
        checkPurpose(user,req.profileId(),req.doctorMode(),req.familyMode());
        return saveDraft(user,req.doctorMode() || req.familyMode()?null:req.profileId(),req.doctorMode()?"DOCTOR":req.familyMode()?"FAMILY_OTC":"USER","MANUAL",req.text(),null,List.of(),"");
    }
    private void checkPurpose(User user,String profileId,boolean doctorMode,boolean familyMode) {
        if(doctorMode && familyMode) throw invalid("请选择一种计划用途");
        if(doctorMode) requireDoctor(user);
        else if(!familyMode) requireSelfPlanProfile(user,profileId);
    }
    private void requireSelfPlanProfile(User user,String profileId) {
        profiles.requirePermission(user,profileId,"ADD_OTC_REMINDER");
        Integer own=jdbc.queryForObject("SELECT COUNT(*) FROM medication_profiles WHERE id=? AND owner_user_id=? AND profile_type='SELF'",Integer.class,profileId,user.getId());
        if(own==null || own!=1) throw invalid("本人用药计划只能保存到本人的档案；为他人建立计划请生成用药计划码");
    }
    public Map<String,String> uploadCredential(User user, MultipartFile file) {
        ImageValue image=readImage(file);
        Draft draft=saveDraft(user,null,"CREDENTIAL","CREDENTIAL","医生认证材料",image,List.of(),"");
        return Map.of("id",draft.id());
    }
    private Draft saveDraft(User user,String profileId,String purpose,String sourceType,String text,ImageValue image,Object candidates,String model) {
        String id=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO plan_imports(id,owner_id,profile_id,purpose,source_type,original_text,image_data,image_mime,extracted_json,model_name)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,id,user.getId(),profileId,purpose,sourceType,text,image==null?null:image.bytes(),image==null?null:image.mime(),encode(candidates),model);
        audit.record(user,"PLAN_IMPORT_DRAFT","录入资料",id,"SUCCESS",Map.of("sourceType",sourceType));
        return new Draft(id,text,sourceType,model,candidates,image!=null);
    }
    private Map<String,Object> ownedSource(User user,String id,boolean lock) {
        var rows=jdbc.queryForList("SELECT * FROM plan_imports WHERE id=? AND owner_id=?"+(lock?" FOR UPDATE":""),id,user.getId());
        if(rows.isEmpty()) throw missing(); return rows.get(0);
    }
    @Transactional
    public ConfirmResult confirm(User user,String id,ConfirmRequest req) {
        if(!req.confirmed()) throw invalid("请先核对计划内容");
        var source=ownedSource(user,id,true);
        // 已丢弃的草稿不能再确认成计划：丢弃意味着用户放弃了这份资料，
        // 里面的原始文字与图片都已被清空，拿空资料建计划只会产出一条来路不明的提醒
        if("DISCARDED".equals(statusOf(source))) throw missing();
        if(source.get("confirmed_result")!=null) return decode(source.get("confirmed_result").toString(),ConfirmResult.class);
        boolean doctorMode="DOCTOR".equals(source.get("purpose"));
        boolean familyMode="FAMILY_OTC".equals(source.get("purpose"));
        if(!doctorMode && !familyMode && !"USER".equals(source.get("purpose"))) throw invalid("认证材料不能转换为计划");
        validatePlans(req.plans());
        ConfirmResult result;
        if(doctorMode || familyMode) {
            Doctor doctor=doctorMode?requireDoctor(user):null;
            if(req.recipientUsername()==null || !req.recipientUsername().matches("[A-Za-z0-9_]{4,64}"))
                throw invalid("请填写接收人的登录用户名（4至64位字母、数字或下划线）");
            var targets=jdbc.queryForList("SELECT id,username FROM users WHERE username=? AND status='ACTIVE' AND closed_at IS NULL",req.recipientUsername());
            if(familyMode && targets.isEmpty()) throw invalid("接收账号不存在或不可用，请核对对方已注册的登录用户名");
            String targetId=targets.isEmpty()?null:targets.get(0).get("id").toString();
            String targetUsername=targets.isEmpty()?req.recipientUsername():targets.get(0).get("username").toString();
            if(user.getId().equals(targetId) || user.getUsername().equalsIgnoreCase(targetUsername)) throw invalid("不能给自己生成计划码，请选择本人用药计划直接录入");
            if(familyMode) {
                if(blank(req.replacesPlanId())!=null) throw invalid("亲友计划码不能替换医生计划");
                for(Candidate p:req.plans()) findAllowedPublishedMedicine(p,false);
            }
            if(blank(req.replacesPlanId())!=null) {
                if(req.plans().size()!=1) throw invalid("改版时一次只修改一条计划");
                var old=doctorPlan(user,req.replacesPlanId());
                if(!req.recipientUsername().equals(old.get("recipientUsername"))) throw invalid("改版计划的接收账号必须与原计划一致");
            }
            String inviteId=UUID.randomUUID().toString(); String code=code(); LocalDateTime until=LocalDateTime.now().plusHours(72);
            jdbc.update("""
                INSERT INTO doctor_plan_invitations(id,doctor_user_id,institution_id,institution_name,doctor_name,source_id,invite_code,recipient_username,plans_json,expires_at,code_type,recipient_user_id)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """,inviteId,user.getId(),doctor==null?null:doctor.institutionId(),doctor==null?null:doctor.institutionName(),doctor==null?user.getDisplayName():doctor.name(),id,code,targetUsername,encode(req.plans()),Timestamp.valueOf(until),doctorMode?"DOCTOR":"FAMILY_OTC",targetId);
            if(blank(req.replacesPlanId())!=null) jdbc.update("UPDATE doctor_plan_invitations SET replaces_plan_id=? WHERE id=?",req.replacesPlanId(),inviteId);
            result=new ConfirmResult(List.of(),code,until.toString(),targetUsername,doctorMode?"DOCTOR":"FAMILY_OTC");
            audit.record(user,doctorMode?"DOCTOR_PLAN_INVITE_CREATE":"FAMILY_OTC_CODE_CREATE","用药计划码",inviteId,"SUCCESS",Map.of("codeType",doctorMode?"DOCTOR":"FAMILY_OTC"));
        } else {
            String profileId=source.get("profile_id").toString();
            requireSelfPlanProfile(user,profileId);
            // 缺省立即开启：老版本客户端不传该字段时保持原有"确认即提醒"的行为
            boolean startReminder=req.startReminder()==null||req.startReminder();
            result=new ConfirmResult(createPlans(user,profileId,req.plans(),id,null,null,startReminder),null,null);
        }
        jdbc.update("UPDATE plan_imports SET confirmed_result=?, status='CONFIRMED' WHERE id=?",encode(result),id);
        return result;
    }

    /* ----------------------- 草稿生命周期：列表 / 恢复 / 丢弃 ----------------------- */

    /**
     * 待核对草稿列表。只列计划类用途（USER / FAMILY_OTC）的 PENDING 草稿：
     * CREDENTIAL 是医生认证材料，归属审核流程，不属于"可继续编辑的计划草稿"。
     */
    @Transactional(readOnly = true)
    public List<PlanImportDtos.DraftSummary> listDrafts(User user) {
        var rows = jdbc.queryForList("""
            SELECT id, source_type, purpose, profile_id, created_at, original_text, image_data IS NOT NULL AS has_image, extracted_json
              FROM plan_imports
             WHERE owner_id = ? AND status = 'PENDING' AND purpose IN ('USER', 'FAMILY_OTC')
             ORDER BY created_at DESC
             LIMIT 20
            """, user.getId());
        List<PlanImportDtos.DraftSummary> result = new ArrayList<>();
        for (var row : rows) {
            String text = row.get("original_text") == null ? "" : row.get("original_text").toString();
            result.add(new PlanImportDtos.DraftSummary(
                row.get("id").toString(),
                row.get("source_type").toString(),
                row.get("purpose").toString(),
                row.get("profile_id") == null ? null : row.get("profile_id").toString(),
                row.get("created_at").toString(),
                text.length() > 80 ? text.substring(0, 80) : text,
                candidateCount(row.get("extracted_json").toString()),
                Boolean.TRUE.equals(row.get("has_image"))));
        }
        return result;
    }

    /** 取回完整草稿用于继续编辑。只允许本人的 PENDING 草稿：已确认的走计划详情，丢弃的不可复活。 */
    @Transactional(readOnly = true)
    public Draft draft(User user, String id) {
        var source = ownedSource(user, id, false);
        requireEditableDraft(source);
        return new Draft(id, source.get("original_text") == null ? "" : source.get("original_text").toString(),
            source.get("source_type").toString(),
            source.get("model_name") == null ? "" : source.get("model_name").toString(),
            decode(source.get("extracted_json").toString(), List.class),
            source.get("image_data") != null);
    }

    /**
     * 丢弃草稿。丢弃不是删行：审计还需要这行存在（谁在何时放弃了哪份资料），
     * 但内容必须脱敏——原始图片与原文属于个人健康信息，留着没有业务价值。
     */
    @Transactional
    public PlanImportDtos.DiscardResult discard(User user, String id) {
        var source = ownedSource(user, id, true);
        requireEditableDraft(source);
        boolean hadImage = source.get("image_data") != null;
        jdbc.update("""
            UPDATE plan_imports
               SET status = 'DISCARDED', discarded_at = NOW(),
                   image_data = NULL, image_mime = NULL, original_text = '', extracted_json = '[]'
             WHERE id = ?
            """, id);
        audit.record(user, "PLAN_IMPORT_DRAFT_DISCARD", "录入资料", id, "SUCCESS",
            Map.of("sourceType", source.get("source_type").toString(), "imageCleared", hadImage));
        return new PlanImportDtos.DiscardResult(id, "DISCARDED", hadImage);
    }

    private void requireEditableDraft(Map<String, Object> source) {
        if ("CREDENTIAL".equals(source.get("purpose"))) throw invalid("认证材料草稿不支持该操作");
        String status = statusOf(source);
        if ("CONFIRMED".equals(status)) throw new BusinessException("DRAFT_ALREADY_CONFIRMED",
            "该草稿已确认生成计划，请到用药计划里查看", HttpStatus.CONFLICT);
        if ("DISCARDED".equals(status)) throw missing();
    }

    /** 兼容迁移前的旧库：status 列由 V29 加入，缺省按 PENDING 处理 */
    private static String statusOf(Map<String, Object> source) {
        return source.get("status") == null ? "PENDING" : source.get("status").toString();
    }

    private static int candidateCount(String extractedJson) {
        try { List<?> list = new com.fasterxml.jackson.databind.ObjectMapper().readValue(extractedJson, List.class);
            return list == null ? 0 : list.size(); }
        catch (Exception e) { return 0; }
    }

    /**
     * 清理超过 7 天仍未确认的 PENDING 草稿（Quartz 定时调用）。
     * 超时草稿与用户主动丢弃同样处理：脱敏留行。CREDENTIAL 除外——
     * 它可能仍是待审核的认证材料，清理会破坏审核流程的取证链。
     */
    public int discardStaleDrafts() {
        return jdbc.update("""
            UPDATE plan_imports
               SET status = 'DISCARDED', discarded_at = NOW(),
                   image_data = NULL, image_mime = NULL, original_text = '', extracted_json = '[]'
             WHERE status = 'PENDING' AND purpose <> 'CREDENTIAL' AND created_at < ?
            """, Timestamp.valueOf(LocalDateTime.now().minusDays(7)));
    }
    private String code() {
        String alphabet="ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; StringBuilder b=new StringBuilder();
        for(int i=0;i<16;i++) b.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return b.toString();
    }
    private void validatePlans(List<Candidate> plans) {
        if(plans==null || plans.isEmpty() || plans.size()>12) throw invalid("每次请确认1至12个药品");
        for(Candidate p:plans) {
            try {
                LocalDate start=LocalDate.parse(p.startDate());
                if(start.isBefore(LocalDate.now()) || start.isAfter(LocalDate.now().plusYears(2))) throw invalid("开始日期须为今天起两年内");
                if(p.medicineName()==null || p.medicineName().isBlank() || p.medicineName().length()>160 || p.dosageText()==null || p.dosageText().isBlank() || p.dosageText().length()>200) throw invalid("请核对药名与用法用量");
                if(p.durationDays()==null || p.durationDays()<1 || p.durationDays()>365 || p.intervalDays()==null || p.intervalDays()<1 || p.intervalDays()>30) throw invalid("请明确填写疗程（1至365天）和间隔（1至30天）");
                if(p.times()==null || p.times().isEmpty() || p.times().size()>8 || new HashSet<>(p.times()).size()!=p.times().size()) throw invalid("请设置1至8个不重复的服药时刻");
                for(String time:p.times()) if(!time.matches("([01]\\d|2[0-3]):[0-5]\\d")) throw invalid("服药时间格式应为HH:mm");
                // 有效期只做"格式合法且真实存在"的校验：过期的药可以录入，
                // 由统计页的到期预警去提醒，录入时直接拦截反而挡住了补录历史用药
                if(p.expiryDate()!=null && !p.expiryDate().isBlank()) {
                    try { LocalDate.parse(p.expiryDate().trim()); }
                    catch(java.time.DateTimeException e) { throw invalid("有效期应为有效日期，例如 2027-06-30"); }
                }
            } catch(java.time.DateTimeException e) { throw invalid("请填写有效的开始日期和时间"); }
        }
    }
    private Map<String,Object> invitation(User user,String code,boolean lock) {
        if(code==null || !code.matches("[A-Z2-9]{16}")) throw missing();
        var rows=jdbc.queryForList("SELECT * FROM doctor_plan_invitations WHERE invite_code=? AND (recipient_user_id=? OR (recipient_user_id IS NULL AND recipient_username=?))"+(lock?" FOR UPDATE":""),code,user.getId(),user.getUsername());
        if(rows.isEmpty()) throw missing(); var invite=rows.get(0);
        Object rawExpiry=invite.get("expires_at");
        LocalDateTime expiry=rawExpiry instanceof LocalDateTime value?value:((Timestamp)rawExpiry).toLocalDateTime();
        if(expiry.isBefore(LocalDateTime.now()) && invite.get("accepted_by")==null) throw missing();
        if(invite.get("accepted_by")!=null && !user.getId().equals(invite.get("accepted_by"))) throw missing();
        return invite;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> preview(User user,String code) {
        var invite=invitation(user,code,false);validateProvider(invite);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("doctorName",invite.get("doctor_name"));result.put("institutionName",invite.get("institution_name"));result.put("expiresAt",invite.get("expires_at").toString());
        result.put("providerName",invite.get("doctor_name"));result.put("codeType",invite.get("code_type"));
        result.put("plans",decode(invite.get("plans_json").toString(),List.class));result.put("accepted",invite.get("accepted_by")!=null);result.put("isRevision",invite.get("replaces_plan_id")!=null);
        return result;
    }
    @Transactional
    public ConfirmResult accept(User user,String code,AcceptRequest request) {
        if(!request.confirmed()) throw invalid("请先确认接收计划");
        var invite=invitation(user,code,true);
        if(!profiles.isOwnProfile(user,request.profileId())) throw missing();
        profiles.requirePermission(user,request.profileId(),"ADD_OTC_REMINDER");
        if(invite.get("accepted_result")!=null) {
            if(!request.profileId().equals(invite.get("accepted_profile_id"))) throw invalid("用药计划码已用于另一个档案");
            return decode(invite.get("accepted_result").toString(),ConfirmResult.class);
        }
        Doctor doctor=validateProvider(invite);
        List<Candidate> plans;
        try { plans=json.readValue(invite.get("plans_json").toString(),new TypeReference<List<Candidate>>(){}); }
        catch(Exception e) { throw new IllegalStateException(e); }
        validatePlans(plans);
        if(invite.get("replaces_plan_id")!=null) {
            if(doctor==null) throw invalid("亲友计划码不能替换医生计划");
            String oldId=invite.get("replaces_plan_id").toString();
            var old=jdbc.queryForList("SELECT id,start_date FROM medication_plans WHERE id=? AND profile_id=? AND created_by=? AND source_type='DOCTOR_PRESCRIPTION' AND status='ACTIVE' AND deleted_at IS NULL FOR UPDATE",oldId,request.profileId(),invite.get("doctor_user_id"));
            if(old.isEmpty()) throw invalid("原计划已发生变化，无法接收此改版，请联系医生重新生成");
            LocalDate replacementStart=LocalDate.parse(plans.get(0).startDate());
            LocalDate oldStart=((java.sql.Date)old.get(0).get("start_date")).toLocalDate();
            boolean stop=!replacementStart.isAfter(LocalDate.now()) || !oldStart.isBefore(replacementStart);
            if(stop) jdbc.update("UPDATE medication_plans SET status='STOPPED' WHERE id=?",oldId);
            else jdbc.update("UPDATE medication_plans SET end_date=CASE WHEN end_date>? THEN ? ELSE end_date END WHERE id=?",java.sql.Date.valueOf(replacementStart.minusDays(1)),java.sql.Date.valueOf(replacementStart.minusDays(1)),oldId);
            jdbc.update("UPDATE reminder_tasks SET status='CANCELLED' WHERE plan_id=? AND status='PENDING' AND scheduled_at>=? AND NOT EXISTS (SELECT 1 FROM medication_records r WHERE r.reminder_task_id=reminder_tasks.id)",oldId,Timestamp.valueOf(LocalDate.parse(plans.get(0).startDate()).atStartOfDay()));
        }
        // 计划码接收是既定医嘱/代录，没有"暂不提醒"的语义，接收后一律立即开启
        var result=new ConfirmResult(createPlans(user,request.profileId(),plans,invite.get("source_id").toString(),invite,doctor,true),null,null);
        if(invite.get("replaces_plan_id")!=null) audit.record(user,"DOCTOR_PLAN_REVISION_ACCEPT","用药计划",result.planIds().get(0),"SUCCESS",Map.of("previousPlanId",invite.get("replaces_plan_id")));
        jdbc.update("UPDATE doctor_plan_invitations SET accepted_by=?,accepted_profile_id=?,accepted_result=? WHERE id=?",user.getId(),request.profileId(),encode(result),invite.get("id"));
        if(doctor!=null) {
        Integer relation=jdbc.queryForObject("SELECT COUNT(*) FROM patient_doctor_relations WHERE doctor_id=? AND profile_id=?",Integer.class,doctor.id(),request.profileId());
        if(relation!=null && relation>0) jdbc.update("UPDATE patient_doctor_relations SET status='ACTIVE',start_at=CURRENT_TIMESTAMP,end_at=NULL WHERE doctor_id=? AND profile_id=?",doctor.id(),request.profileId());
        else jdbc.update("INSERT INTO patient_doctor_relations(id,profile_id,doctor_id,relation_type,status,applicant_id,confirmer_id,start_at) VALUES(?,?,?,'AUTH_CODE','ACTIVE',?,?,CURRENT_TIMESTAMP)",UUID.randomUUID().toString(),request.profileId(),doctor.id(),user.getId(),invite.get("doctor_user_id"));
        }
        audit.record(user,doctor==null?"FAMILY_OTC_CODE_ACCEPT":"DOCTOR_PLAN_ACCEPT","用药计划码",invite.get("id").toString(),"SUCCESS",Map.of("profileId",request.profileId(),"plans",result.planIds().size()));
        return result;
    }
    private Doctor validateProvider(Map<String,Object> invite) {
        String provider=invite.get("doctor_user_id").toString();
        if("DOCTOR".equals(invite.get("code_type"))) {
            Doctor doctor=requireDoctor(provider);
            if(!doctor.institutionId().equals(invite.get("institution_id"))) throw missing();
            return doctor;
        }
        if(!"FAMILY_OTC".equals(invite.get("code_type"))) throw missing();
        Integer active=jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE' AND closed_at IS NULL",Integer.class,provider);
        if(active==null || active!=1) throw missing();
        try { for(Candidate p:json.readValue(invite.get("plans_json").toString(),new TypeReference<List<Candidate>>(){})) findAllowedPublishedMedicine(p,false); }
        catch(com.fasterxml.jackson.core.JsonProcessingException e) {throw new IllegalStateException(e);}
        return null;
    }
    private List<String> createPlans(User user,String profileId,List<Candidate> plans,String sourceId,Map<String,Object> invite,Doctor doctor,boolean startReminder) {
        jdbc.queryForList("SELECT id FROM medication_profiles WHERE id=? FOR UPDATE",profileId);
        List<String> ids=new ArrayList<>();
        for(Candidate p:plans) {
            String provider=invite==null?user.getId():invite.get("doctor_user_id").toString();
            String creator=doctor==null?user.getId():provider;
            String medicineId=resolveMedicine(user,p,doctor!=null);
            LocalDate start=LocalDate.parse(p.startDate()),end=start.plusDays(p.durationDays()-1L);
            if(reminders.findConflictingPlan(profileId,medicineId,start,end)!=null) throw new BusinessException("PLAN_CONFLICT","该档案已有同药品的重叠计划，请调整已有计划",HttpStatus.CONFLICT);
            String planId=UUID.randomUUID().toString();
            String rule=encode(Map.of("times",p.times(),"intervalDays",p.intervalDays(),"durationDays",p.durationDays()));
            String source=doctor!=null?"DOCTOR_PRESCRIPTION":invite!=null?"GUARDIAN_OTC":(profiles.isOwnProfile(user,profileId)?"SELF_OTC":"GUARDIAN_OTC");
            /*
             * 库存与有效期是用户在核对草稿时手填的（模型不会提取）：
             * - 只登记总数时才记剩余量，初始剩余 = 总数，否则统计里不估算耗尽天数；
             * - 没填数量单位时沿用剂量单位，避免出现"30 片 / 每次 1"这种对不上的口径。
             */
            String doseUnit=blank(p.doseUnit())==null?null:p.doseUnit().trim();
            String quantityUnit=blank(p.quantityUnit())==null?doseUnit:p.quantityUnit().trim();
            LocalDate expiry=blank(p.expiryDate())==null?null:LocalDate.parse(p.expiryDate().trim());
            reminders.insertPlan(planId,profileId,medicineId,source,creator,p.dosageText(),
                p.doseAmount(),doseUnit,"每"+p.intervalDays()+"天，服药日"+p.times().size()+"次",
                p.totalQuantity(),p.totalQuantity(),quantityUnit,rule,start,end,expiry);
            /*
             * 未勾选「立即开启提醒」时只落计划，不生成任何剂次：
             * 没有待服任务的计划不会触发提醒，用户在计划列表里开启时再按 schedule_rule 排期。
             */
            if(!startReminder) reminders.setReminderEnabled(planId,false);
            else for(int day=0;day<p.durationDays();day+=p.intervalDays()) for(String time:p.times()) {
                LocalDateTime at=LocalDateTime.of(start.plusDays(day),LocalTime.parse(time)); boolean past=!at.isAfter(LocalDateTime.now());
                String task=reminders.upsertTask(planId,at,past?"SKIPPED":"PENDING");
                if(past) reminders.insertRecord(UUID.randomUUID().toString(),task,"SKIPPED",p.medicineName(),user.getId(),"USER","计划确认时该时间点已过");
            }
            jdbc.update("INSERT INTO plan_origins(plan_id,source_id,invitation_id,provided_by,provided_name,institution_name,confirmed_by) VALUES(?,?,?,?,?,?,?)",
                planId,sourceId,invite==null?null:invite.get("id"),provider,invite==null?user.getDisplayName():invite.get("doctor_name"),doctor==null?null:doctor.institutionName(),user.getId());
            if(invite!=null && invite.get("replaces_plan_id")!=null) jdbc.update("UPDATE plan_origins SET previous_plan_id=? WHERE plan_id=?",invite.get("replaces_plan_id"),planId);
            audit.record(user,"PLAN_IMPORT_CONFIRM","用药计划",planId,"SUCCESS",Map.of("sourceId",sourceId,"sourceType",source,"startReminder",startReminder));
            ids.add(planId);
        }
        return ids;
    }
    private String resolveMedicine(User user,Candidate p,boolean doctor) {
        String published=findAllowedPublishedMedicine(p,doctor);
        if(published!=null) return published;
        var existing=jdbc.queryForList("SELECT id FROM medicines WHERE status='DRAFT' AND created_by=? AND display_name=?",user.getId(),p.medicineName().trim());
        if(!existing.isEmpty()) return existing.get(0).get("id").toString();
        var categories=jdbc.queryForList("SELECT id,active_version FROM medicine_categories WHERE category_type=? AND status='ACTIVE' ORDER BY id LIMIT 1",doctor?"PRESCRIPTION":"OTC");
        if(categories.isEmpty()) throw invalid("请管理员先维护药品分类");
        String id=UUID.randomUUID().toString();var category=categories.get(0);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?,?,?,'DRAFT',?)",id,p.medicineName().trim(),p.medicineName().trim(),category.get("id"),category.get("active_version"),user.getId());
        return id;
    }
    private String findAllowedPublishedMedicine(Candidate p,boolean doctor) {
        var matches=jdbc.queryForList("""
            SELECT m.id,c.category_type,m.display_name,m.generic_name,
                (SELECT COUNT(*) FROM special_medicine_catalog sp WHERE sp.medicine_id=m.id AND sp.status='ACTIVE'
                   AND (sp.effective_to IS NULL OR sp.effective_to>CURRENT_TIMESTAMP)) AS special_count
            FROM medicines m JOIN medicine_categories c ON c.id=m.category_id
            WHERE m.status='PUBLISHED' AND c.status='ACTIVE' AND
                ((? IS NOT NULL AND m.id=?) OR (? IS NULL AND (m.display_name=? OR m.generic_name=?)))
            ORDER BY m.id
            """,blank(p.medicineId()),blank(p.medicineId()),blank(p.medicineId()),p.medicineName().trim(),p.medicineName().trim());
        if(!matches.isEmpty()) {
            var m=matches.get(0); String kind=m.get("category_type").toString();
            if(Set.of("SPECIAL","CONTROLLED").contains(kind) || ((Number)m.get("special_count")).intValue()>0) throw invalid("特殊管理药品需走专门的证明流程，不能由识别入口直接创建");
            if(!p.medicineName().trim().equals(m.get("display_name")) && !p.medicineName().trim().equals(m.get("generic_name"))) throw invalid("药品名称与所选目录不一致，请重新核对");
            if(!doctor && !"OTC".equals(kind)) throw invalid("处方药不能通过亲友代录，请通过医生用药计划码接收");
            return m.get("id").toString();
        }
        if(blank(p.medicineId())!=null) throw invalid("所选药品不存在或未发布");
        if(!doctor && !p.customOtcConfirmed()) throw invalid("目录外药品需要明确确认属于非处方药，并核对原始资料");
        return null;
    }
    private String blank(String s) { return s==null||s.isBlank()?null:s; }
    private List<Map<String,Object>> fields(List<Map<String,Object>> rows,String... names) {
        return rows.stream().map(row->{ Map<String,Object> value=new LinkedHashMap<>(); for(String name:names) value.put(name,row.get(name)); return value; }).toList();
    }
    public List<Map<String,Object>> planCodes(User user) {
        var rows=jdbc.queryForList("SELECT id,invite_code AS `inviteCode`,code_type AS `codeType`,recipient_username AS `recipientUsername`,doctor_name AS `providerName`,institution_name AS `institutionName`,expires_at AS `expiresAt`,accepted_by IS NOT NULL AS accepted,created_at AS `createdAt`,plans_json AS `plansJson` FROM doctor_plan_invitations WHERE doctor_user_id=? ORDER BY created_at DESC LIMIT 100",user.getId());
        var result=fields(rows,"id","inviteCode","codeType","recipientUsername","providerName","institutionName","expiresAt","accepted","createdAt");
        for(int i=0;i<result.size();i++) result.get(i).put("plans",decode(rows.get(i).get("plansJson").toString(),List.class));
        return result;
    }
    public List<Map<String,Object>> doctorInvitations(User user) {
        requireDoctor(user);
        var result=fields(jdbc.queryForList("SELECT id,invite_code AS `inviteCode`,recipient_username AS `recipientUsername`,institution_name AS `institutionName`,doctor_name AS `doctorName`,expires_at AS `expiresAt`,accepted_by IS NOT NULL AS accepted,created_at AS `createdAt` FROM doctor_plan_invitations WHERE doctor_user_id=? AND code_type='DOCTOR' ORDER BY created_at DESC LIMIT 100",user.getId()),"id","inviteCode","recipientUsername","institutionName","doctorName","expiresAt","accepted","createdAt");
        for(var item:result) item.put("acceptedPlans",fields(jdbc.queryForList("SELECT p.id,m.display_name AS `medicineName`,p.status FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id JOIN plan_origins o ON o.plan_id=p.id WHERE o.invitation_id=?",item.get("id")),"id","medicineName","status"));
        return result;
    }
    public Map<String,Object> doctorPlan(User user,String id) {
        requireDoctor(user);
        var rows=jdbc.queryForList("SELECT p.*,m.display_name,m.status AS medicine_status,u.username FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id JOIN plan_origins o ON o.plan_id=p.id JOIN users u ON u.id=o.confirmed_by WHERE p.id=? AND p.created_by=? AND p.source_type='DOCTOR_PRESCRIPTION' AND p.status='ACTIVE' AND p.deleted_at IS NULL",id,user.getId());
        if(rows.isEmpty()) throw missing();var row=rows.get(0);profiles.requirePermission(user,row.get("profile_id").toString(),"VIEW_REMINDERS");
        Object rawRule=row.get("schedule_rule");
        String rule=rawRule instanceof byte[] bytes?new String(bytes,java.nio.charset.StandardCharsets.UTF_8):rawRule.toString();
        Map<String,Object> plan=new LinkedHashMap<>(decode(rule,Map.class));
        plan.put("medicineId","PUBLISHED".equals(row.get("medicine_status"))?row.get("medicine_id"):null);plan.put("medicineName",row.get("display_name"));plan.put("dosageText",row.get("dosage_text"));plan.put("startDate",LocalDate.now().toString());plan.put("customOtcConfirmed",false);
        return Map.of("plan",plan,"recipientUsername",row.get("username"));
    }
    public Map<String,Object> origin(User user,String planId) {
        var plans=jdbc.queryForList("SELECT profile_id FROM medication_plans WHERE id=?",planId);
        if(plans.isEmpty()) throw missing(); profiles.requirePermission(user,plans.get(0).get("profile_id").toString(),"VIEW_REMINDERS");
        var rows=jdbc.queryForList("""
            SELECT o.source_id AS `sourceId`,o.provided_name AS `providedName`,o.institution_name AS `institutionName`,
                o.confirmed_at AS `confirmedAt`,s.source_type AS `sourceType`,s.original_text AS `originalText`,
                s.model_name AS `modelName`,s.image_mime IS NOT NULL AS `imageAvailable`,o.previous_plan_id AS `previousPlanId`,c.code_type AS `providerType`
            FROM plan_origins o JOIN plan_imports s ON s.id=o.source_id LEFT JOIN doctor_plan_invitations c ON c.id=o.invitation_id WHERE o.plan_id=?
            """,planId);
        Map<String,Object> result=new LinkedHashMap<>(); if(!rows.isEmpty()) result.putAll(fields(rows,"sourceId","providedName","institutionName","confirmedAt","sourceType","originalText","modelName","imageAvailable","previousPlanId","providerType").get(0));
        result.put("operations",fields(jdbc.queryForList("SELECT l.action,l.created_at AS `createdAt`,u.display_name AS `actorName` FROM audit_logs l LEFT JOIN users u ON u.id=l.actor_id WHERE l.resource_id=? ORDER BY l.created_at DESC LIMIT 30",planId),"action","createdAt","actorName"));
        result.put("note",rows.isEmpty()?"该计划为原有录入记录，暂无关联原始资料":"计划内容由录入者核对确认；模型识别结果不等同于医生医嘱");
        return result;
    }
    public ImageValue image(User user,String id) {
        var rows=jdbc.queryForList("SELECT owner_id,purpose,image_data,image_mime FROM plan_imports WHERE id=?",id);
        if(rows.isEmpty()) throw missing();var row=rows.get(0);
        boolean allowed=user.getId().equals(row.get("owner_id"));
        if("CREDENTIAL".equals(row.get("purpose")) && user.getRoles().stream().anyMatch(r->"ADMIN".equals(r.getCode()))) allowed=true;
        if(!allowed) {
            var targets=jdbc.queryForList("SELECT p.profile_id FROM plan_origins o JOIN medication_plans p ON p.id=o.plan_id WHERE o.source_id=?",id);
            allowed=targets.stream().anyMatch(t->profiles.hasPermission(user,t.get("profile_id").toString(),"VIEW_REMINDERS"));
        }
        if(!allowed || row.get("image_data")==null) throw missing();
        return new ImageValue((byte[])row.get("image_data"),row.get("image_mime").toString());
    }
    public ImageValue credentialMaterial(User admin,String doctorId) {
        if(admin.getRoles().stream().noneMatch(r->"ADMIN".equals(r.getCode()))) throw missing();
        var rows=jdbc.queryForList("SELECT proof_file_key FROM doctor_profiles WHERE id=?",doctorId);
        if(rows.isEmpty() || rows.get(0).get("proof_file_key")==null) throw missing();
        return image(admin,rows.get(0).get("proof_file_key").toString());
    }
}
