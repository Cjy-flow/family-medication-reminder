package com.example.medremind.service;

import com.example.medremind.ai.PlanExtractionClient;
import com.example.medremind.domain.User;
import com.example.medremind.dto.PlanImportDtos;
import com.example.medremind.dto.PlanImportDtos.*;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.ReminderRepository.Publication;
import com.example.medremind.repository.PlanHistoryRepository;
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
    private final CryptoService crypto;
    private final NotificationService notifications;
    private final PlanInventoryService stock;
    private final ReminderAlertService alerts;
    private final PlanHistoryRepository history;
    private final ReminderService schedule;
    private final PlanConflictService planConflicts;
    private static final SecureRandom RANDOM=new SecureRandom();
    public PlanImportService(JdbcTemplate jdbc, MedicationProfileService profiles, ReminderRepository reminders,
                             PlanExtractionClient extraction, ObjectMapper json, AuditService audit, CryptoService crypto,
                             NotificationService notifications, PlanInventoryService stock, ReminderAlertService alerts,
                             PlanHistoryRepository history, ReminderService schedule, PlanConflictService planConflicts) {
        this.history=history;
        this.schedule=schedule;
        this.planConflicts=planConflicts;
        this.stock=stock; this.alerts=alerts;
        this.jdbc=jdbc; this.profiles=profiles; this.reminders=reminders; this.extraction=extraction; this.json=json; this.audit=audit;
        this.crypto=crypto;
        this.notifications=notifications;
    }
    /** 原文是个人健康信息：落库加密，读取展示与继续编辑时解密；旧明文原样返回，解密失败按空串软失败 */
    private String readOriginal(Object value) { return value == null ? "" : crypto.decrypt(value.toString()); }
    private BusinessException invalid(String message) { return new BusinessException("INVALID_PLAN_INPUT",message,HttpStatus.BAD_REQUEST); }
    private BusinessException missing() { return new BusinessException("SOURCE_NOT_FOUND","资料不存在、已失效或无权访问",HttpStatus.NOT_FOUND); }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); } }
    private <T> T decode(String value, Class<T> type) { try { return json.readValue(value,type); } catch(Exception e) { throw new IllegalStateException(e); } }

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
    public Draft extract(User user, String profileId, boolean familyMode, String sourceType, String text, MultipartFile file, boolean consent) {
        checkPurpose(user,profileId,familyMode);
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
        return saveDraft(user,blank(profileId),familyMode?"FAMILY_OTC":"USER",sourceType,original,image,result.candidates(),result.model());
    }
    public Draft manual(User user, ManualRequest req) {
        checkPurpose(user,req.profileId(),req.familyMode());
        return saveDraft(user,blank(req.profileId()),req.familyMode()?"FAMILY_OTC":"USER","MANUAL",req.text(),null,List.of(),"");
    }
    private void checkPurpose(User user,String profileId,boolean familyMode) {
        if(!familyMode) {
            requireSelfPlanProfile(user,profileId);
        } else if (blank(profileId) != null) {
            profiles.requirePermission(user,profileId,"ADD_OTC_REMINDER");
            if (profiles.isPersonalProfile(user,profileId)) throw invalid("照护计划不能保存到本人档案");
        }
    }
    private void requireSelfPlanProfile(User user,String profileId) {
        profiles.requirePermission(user,profileId,"ADD_OTC_REMINDER");
        if(!profiles.isPersonalProfile(user,profileId)) throw invalid("本人用药计划只能保存到本人的档案");
    }
    private Draft saveDraft(User user,String profileId,String purpose,String sourceType,String text,ImageValue image,Object candidates,String model) {
        String id=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO plan_imports(id,owner_id,profile_id,purpose,source_type,original_text,image_data,image_mime,extracted_json,model_name)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,id,user.getId(),profileId,purpose,sourceType,crypto.encrypt(text),image==null?null:image.bytes(),image==null?null:image.mime(),encode(candidates),model);
        audit.record(user,"PLAN_IMPORT_DRAFT","录入资料",id,"SUCCESS",Map.of("sourceType",sourceType));
        return new Draft(id,text,sourceType,model,candidates,image!=null,purpose,profileId,null,null);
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
        boolean familyMode="FAMILY_OTC".equals(source.get("purpose"));
        if(!familyMode && !"USER".equals(source.get("purpose"))) throw invalid("认证材料不能转换为计划");
        validatePlans(req.plans());
        validateInventory(req.plans());
        // 缺省立即开启：老版本客户端不传该字段时保持原有"确认即提醒"的行为
        boolean startReminder=req.startReminder()==null||req.startReminder();
        ConfirmResult result;
        String replace = blank(req.replacesPlanId());
        if (replace != null && (!familyMode || req.replacesRevision()==null || req.plans().size()!=1))
            throw invalid("替换时请指定一条原计划和一条新计划");
        if(familyMode) {
            /*
             * 家属代录只按「照护授权关系」直发，收件人只有一个：
             * 发送人必须在这份被照护人档案上持有 ADD_OTC_REMINDER，接收账号由档案
             * 归属解析，不需要对方用户名，也不生成需要复制粘贴的计划码。
             * 这里**只生成待接收的计划**，不创建任何提醒——提醒在接收方确认那一刻才建。
             */
            if(req.targetProfileId()==null || req.targetProfileId().isBlank())
                throw invalid("请选择要发送的被照护人档案；发送前需由对方同意照护申请并授权代录计划");
            String targetProfileId = req.targetProfileId().trim();
            requireDraftTarget(source,targetProfileId);
            var locked = jdbc.queryForList("SELECT owner_user_id FROM medication_profiles WHERE id=? AND status='ACTIVE' FOR UPDATE",targetProfileId);
            if (locked.isEmpty()) throw missing();
            profiles.requirePermission(user,targetProfileId,"ADD_OTC_REMINDER");
            if (profiles.isMaintainedDependent(user, targetProfileId)) {
                if (replace!=null) throw invalid("未交接的档案不能替换已发送计划");
                if (locked.get(0).get("owner_user_id") != null) throw invalid("档案已接收，请刷新后发送计划");
                result = new ConfirmResult(
                    createPlans(user, targetProfileId, req.plans(), id, null, startReminder), null, null);
                jdbc.update("UPDATE plan_imports SET confirmed_result=?, status='CONFIRMED' WHERE id=?",encode(result),id);
                return result;
            }
            if(profiles.isOwnProfile(user,targetProfileId))
                throw invalid("这是你本人的档案，请选择「本人用药计划」直接保存");
            var owners=jdbc.queryForList("""
                SELECT u.id,u.username,u.display_name FROM medication_profiles p
                  JOIN users u ON u.id=p.owner_user_id
                 WHERE p.id=? AND p.status='ACTIVE' AND u.status='ACTIVE' AND u.closed_at IS NULL
                """,targetProfileId);
            if(owners.isEmpty()) throw invalid("该档案没有可接收计划的账号，请让对方补全档案归属");
            String targetId=owners.get(0).get("id").toString();
            String targetUsername=owners.get(0).get("username").toString();
            String recipientName=String.valueOf(owners.get(0).get("display_name"));
            if(user.getId().equals(targetId) || user.getUsername().equalsIgnoreCase(targetUsername))
                throw invalid("不能把计划发送给自己，请选择「本人用药计划」直接录入");
            for(Candidate p:req.plans()) findAllowedPublishedMedicine(p);
            Publication base = null;
            if (replace != null) {
                base = requireBase(user.getId(),targetProfileId,replace,req.replacesRevision());
                if (!targetId.equals(base.recipient()) || !user.getId().equals(base.sender())) throw missing();
            }
            result = send(user,id,targetProfileId,targetId,targetUsername,recipientName,req.plans(),startReminder,
                base,base==null?null:"REPLACE");
        } else {
            String profileId=source.get("profile_id").toString();
            requireSelfPlanProfile(user,profileId);
            result=new ConfirmResult(createPlans(user,profileId,req.plans(),id,null,startReminder),null,null);
        }
        jdbc.update("UPDATE plan_imports SET confirmed_result=?, status='CONFIRMED' WHERE id=?",encode(result),id);
        return result;
    }

    /* ----------------------- 草稿生命周期：列表 / 恢复 / 丢弃 ----------------------- */

    /**
     * 待核对草稿列表。只列计划类用途（USER / FAMILY_OTC）的 PENDING 草稿：
     * CREDENTIAL 属于已下线的历史草稿用途，不属于"可继续编辑的计划草稿"。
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
            String text = readOriginal(row.get("original_text"));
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
        Object target = source.get("target_profile_id");
        Object start = source.get("start_reminder");
        return new Draft(id, readOriginal(source.get("original_text")),
            source.get("source_type").toString(),
            source.get("model_name") == null ? "" : source.get("model_name").toString(),
            decode(source.get("extracted_json").toString(), List.class),
            source.get("image_data") != null,
            source.get("purpose").toString(),
            source.get("profile_id") == null ? null : source.get("profile_id").toString(),
            target == null ? null : target.toString(),
            start == null ? null : startReminderOf(source));
    }

    /**
     * 保存草稿：只更新候选内容与收件设置，不创建计划、不发送给任何人。
     *
     * 与 confirm 共用 validatePlans，保证"保存时能过、确认时才报错"不会发生；
     * startReminder 允许为 null（尚未选择），恢复时按默认开启展示。
     */
    @Transactional
    public Draft updateDraft(User user, String id, UpdateDraftRequest req) {
        var source = ownedSource(user, id, true);
        requireEditableDraft(source);
        validatePlans(req.plans());
        boolean family = "FAMILY_OTC".equals(source.get("purpose"));
        String target = family ? blank(req.targetProfileId()) : null;
        if (family) requireDraftTarget(source,target);
        if (target != null) profiles.requirePermission(user, target, "ADD_OTC_REMINDER");
        jdbc.update("UPDATE plan_imports SET extracted_json=?, target_profile_id=?, start_reminder=? WHERE id=?",
            encode(req.plans()), target, req.startReminder(), id);
        audit.record(user, "PLAN_IMPORT_DRAFT_UPDATE", "录入资料", id, "SUCCESS",
            Map.of("plans", req.plans().size(), "startReminder", String.valueOf(req.startReminder())));
        return draft(user, id);
    }

    private void requireDraftTarget(Map<String,Object> source,String target) {
        Object bound = source.get("profile_id");
        if (bound != null && !bound.toString().equals(target)) {
            throw invalid("照护草稿已绑定档案，如需为其他人录入，请新建草稿");
        }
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
     * 它可能仍是待审核的历史认证材料，清理会破坏审核流程的取证链。
     */
    public int discardStaleDrafts() {
        return jdbc.update("""
            UPDATE plan_imports
               SET status = 'DISCARDED', discarded_at = NOW(),
                   image_data = NULL, image_mime = NULL, original_text = '', extracted_json = '[]'
             WHERE status = 'PENDING' AND purpose <> 'CREDENTIAL' AND created_at < ?
            """, Timestamp.valueOf(LocalDateTime.now().minusDays(7)));
    }
    // 授权直发、补充计划和版本变更共用消息、确认凭证和一次性接收结果。
    private ConfirmResult send(User user,String source,String profile,String recipient,String username,String name,
                               List<Candidate> plans,boolean start,Publication base,String kind) {
        String id=UUID.randomUUID().toString();
        String token=code();
        LocalDateTime until=LocalDateTime.now().plusHours(72);
        String before=null;
        if (base!=null) {
            if (!jdbc.queryForList("""
                SELECT id FROM plan_invitations WHERE base_plan_id=? AND accepted_by IS NULL
                  AND closed_status IS NULL AND expires_at>CURRENT_TIMESTAMP FOR UPDATE
                """,base.id()).isEmpty()) throw invalid("已有待确认的版本，请先处理或撤回本次变更");
            var current=history.plan(profile,base.id());
            current.put("startDate",current.get("startDate").toString());
            before=encode(fields(List.of(current),"id","medicineName","dosageText","doseAmount","doseUnit",
                "startDate","durationDays","intervalDays","times","statusLabel").get(0));
        }
        jdbc.update("""
            INSERT INTO plan_invitations(id,provider_user_id,provider_name,source_id,invite_code,recipient_username,
                recipient_user_id,target_profile_id,delivery,code_type,start_reminder,plans_json,expires_at,created_at,
                base_plan_id,base_revision,change_kind,before_json)
            VALUES(?,?,?,?,?,?,?,?,'AUTHORIZATION','FAMILY_OTC',?,?,?,CURRENT_TIMESTAMP,?,?,?,?)
            """,id,user.getId(),user.getDisplayName(),source,token,username,recipient,profile,start,encode(plans),
            Timestamp.valueOf(until),base==null?null:base.id(),base==null?null:base.revision(),kind,before);
        notifications.notify(recipient,"FAMILY",base==null?user.getDisplayName()+" 为你建立了一份用药计划":"用药计划变更待确认",
            base==null?"共 "+plans.size()+" 个药品。点开核对后接收，"+(start?"接收后将按计划提醒服药。":"接收后只保存计划，暂不开启提醒。")
                :"请核对原计划与新安排。确认前原计划保持不变。",
            "/pages/plan-code/plan-code?code="+token);
        audit.record(user,"FAMILY_PLAN_SHARE","用药计划转交",id,"SUCCESS",Map.of("sourceId",source,"planCount",plans.size()));
        return new ConfirmResult(List.of(),token,until.toString(),username,"FAMILY_OTC","AUTHORIZATION",name);
    }

    private Publication requireBase(String actorId,String profile,String id,int revision) {
        var base=reminders.lockPublication(id);
        if (base==null || !profile.equals(base.profile())) throw missing();
        var plan=reminders.findPlan(id);
        if (plan==null || !("SELF_OTC".equals(plan.sourceType()) || "GUARDIAN_OTC".equals(plan.sourceType()))) throw missing();
        boolean authorizedViewer = profiles.hasPermissionForUser(actorId, profile, "VIEW_REMINDERS");
        if (!actorId.equals(base.recipient())
            && !actorId.equals(base.sender())
            && !authorizedViewer
            && !jdbc.queryForList("SELECT id FROM medication_profiles WHERE id=? AND primary_contact_user_id=? AND owner_user_id IS NULL",
                profile,actorId).isEmpty()) throw missing();
        if (!base.active() || base.revision()!=revision) throw invalid("原计划已变更或停止，请刷新后核对");
        if (base.recipient()!=null && base.username()==null) throw missing();
        return base;
    }

    /** 计划改版按实际发生变化的字段逐项校验授权：换药/剂量 vs 服药时间/周期，互不代替 */
    private record RevisionNeeds(boolean medicine, boolean schedule) { }

    private RevisionNeeds revisionNeeds(String profile, Publication base, Candidate next, boolean medicineChange) {
        Map<String,Object> current = history.plan(profile, base.id());
        if (current == null) throw missing();
        boolean medicineChanged = medicineChange
            || !Objects.equals(next.medicineName(), current.get("medicineName"))
            || !Objects.equals(blank(next.dosageText()), current.get("dosageText"))
            || !Objects.equals(blank(next.doseUnit()), current.get("doseUnit"))
            || !numericEquals(next.doseAmount(), current.get("doseAmount"));
        boolean scheduleChanged = false;
        List<String> nextTimes = next.times() == null ? List.of() : new ArrayList<>(next.times());
        nextTimes.removeIf(Objects::isNull);
        Collections.sort(nextTimes);
        List<?> currentTimes = current.get("times") instanceof List<?> list ? list : List.of();
        List<String> oldTimes = new ArrayList<>(currentTimes.stream().map(String::valueOf).toList());
        Collections.sort(oldTimes);
        if (!nextTimes.equals(oldTimes)
            || !Objects.equals(next.intervalDays(), intOf(current.get("intervalDays")))
            || !Objects.equals(next.durationDays(), intOf(current.get("durationDays")))
            || !Objects.equals(next.startDate(), str(current.get("startDate")))) {
            scheduleChanged = true;
        }
        return new RevisionNeeds(medicineChanged, scheduleChanged);
    }

    private void requireRevisionPermissions(User actor, String profile, Publication base,
                                            Candidate next, boolean medicineChange) {
        RevisionNeeds needs = revisionNeeds(profile, base, next, medicineChange);
        if (needs.medicine()) profiles.requirePermission(actor, profile, "EDIT_PLAN_MEDICINE");
        if (needs.schedule()) profiles.requirePermission(actor, profile, "EDIT_PLAN_SCHEDULE");
    }

    /** 照护人发起/发送的变更在被接收前再次核验其授权仍然有效（撤权后旧邀请不能继续生效） */
    private void requireSenderPermissions(String senderId, String profile, Publication base,
                                          Candidate next, boolean medicineChange) {
        RevisionNeeds needs = revisionNeeds(profile, base, next, medicineChange);
        if (needs.medicine() && !profiles.hasPermissionForUser(senderId, profile, "EDIT_PLAN_MEDICINE"))
            throw invalid("代录授权已失效，请重新核对授权");
        if (needs.schedule() && !profiles.hasPermissionForUser(senderId, profile, "EDIT_PLAN_SCHEDULE"))
            throw invalid("代录授权已失效，请重新核对授权");
    }

    private static String str(Object value) { return value == null ? null : String.valueOf(value); }
    private static boolean numericEquals(Object a, Object b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        try {
            return new java.math.BigDecimal(String.valueOf(a)).compareTo(new java.math.BigDecimal(String.valueOf(b))) == 0;
        } catch (Exception e) {
            return String.valueOf(a).equals(String.valueOf(b));
        }
    }
    private static Integer intOf(Object value) {
        if (value instanceof Number n) return n.intValue();
        try { return value == null ? null : Integer.valueOf(String.valueOf(value)); }
        catch (Exception e) { return null; }
    }

    private void terminate(User actor,Publication base,String reason) {
        boolean withdraw="WITHDRAW".equals(reason);
        int changed=jdbc.update("""
            UPDATE medication_plans SET status='STOPPED',reminder_enabled=0,paused_at=NULL,
                plan_revision=plan_revision+1,withdrawn_at=? WHERE id=? AND profile_id=? AND status='ACTIVE'
            """,withdraw?Timestamp.valueOf(LocalDateTime.now()):null,base.id(),base.profile());
        if (changed!=1) throw invalid("计划已处理，请刷新");
        reminders.cancelPendingTasksOfPlan(base.id());
        alerts.scanStockPlan(base.id(),LocalDate.now());
        audit.record(actor,"PLAN_"+reason,"用药计划",base.id(),"SUCCESS",Map.of("profileId",base.profile()));
    }

    @Transactional
    public Map<String,Object> end(User actor,String id,EndRequest req,boolean withdraw) {
        var base=requireBase(actor.getId(),req.profileId(),id,req.revision());
        if (withdraw && (!actor.getId().equals(base.sender()) || base.recipient()==null
            || !base.recipient().equals(req.recipientId()) || actor.getId().equals(base.recipient()))) throw missing();
        profiles.requirePermission(actor, req.profileId(), "DELETE_OWN_REMINDER");
        terminate(actor,base,withdraw?"WITHDRAW":"STOP");
        jdbc.update("""
            UPDATE plan_invitations SET closed_status='REVOKED' WHERE base_plan_id=?
              AND accepted_by IS NULL AND closed_status IS NULL
            """,id);
        if (withdraw) notifications.notify(base.recipient(),"FAMILY","用药计划已撤回",
            actor.getDisplayName()+" 已撤回「"+reminders.findPlan(id).medicineName()+"」。停止的是小程序提醒，不代表停止用药。",
            "/pages/plan-list/plan-list?profileId="+base.profile()+"&planId="+id);
        return Map.of("id",id,"status",withdraw?"WITHDRAWN":"STOPPED");
    }

    private void validateChange(Publication base,Candidate next,boolean medicineChange) {
        var current=history.plan(base.profile(),base.id());
        LocalDate original=LocalDate.parse(current.get("startDate").toString());
        validatePlans(List.of(next),original);
        if (LocalDate.parse(next.startDate()).plusDays(next.durationDays()-1).isBefore(LocalDate.now()))
            throw invalid("新的周期已结束，请核对日期");
        if (next.doseAmount()!=null && next.doseAmount().stripTrailingZeros().scale()>2)
            throw invalid("单次剂量最多两位小数");
        if ((next.doseAmount()==null)!=(blank(next.doseUnit())==null)) throw invalid("请同时填写单次剂量和单位");
        if (medicineChange) {
            if (next.medicineName().equals(current.get("medicineName")) && blank(next.medicineId())==null)
                throw invalid("请核对原计划药品编号");
            validateInventory(List.of(next));
            findAllowedPublishedMedicine(next);
        } else if (!Objects.equals(next.medicineId(),current.get("medicineId"))
            || !Objects.equals(next.medicineName(),current.get("medicineName"))) throw invalid("药品已变化，请重新核对");
    }

    @Transactional
    public Map<String,Object> revise(User actor,String id,ChangeRequest req) {
        var base=requireBase(actor.getId(),req.profileId(),id,req.revision());
        var next=req.plan();
        var plan=reminders.findPlan(id);
        boolean medicineChange=!plan.medicineName().equals(next.medicineName()) || !plan.medicineId().equals(next.medicineId());
        requireRevisionPermissions(actor, req.profileId(), base, next, medicineChange);
        validateChange(base,next,medicineChange);
        if (!medicineChange && base.sender()==null) {
            schedule.applyRevision(actor,plan,next);
            return Map.of("id",id,"pending",false);
        }
        // 换药不沿用旧药盒，也不改变历史记录的药品归属。
        var draft=saveDraft(actor,base.profile(),base.sender()==null?"USER":"FAMILY_OTC","MANUAL",
            next.medicineName(),null,List.of(next),"");
        ConfirmResult result;
        if (base.sender()!=null) {
            result=send(actor,draft.id(),base.profile(),base.recipient(),base.username(),base.recipientName(),
                List.of(next),base.enabled() && !base.paused(),base,medicineChange?"MEDICINE":"EDIT");
        } else {
            terminate(actor,base,"REPLACE");
            var ids=createPlans(actor,base.profile(),List.of(next),draft.id(),null,base.enabled()&&!base.paused());
            if (base.paused()) preservePause(ids.get(0));
            jdbc.update("UPDATE plan_origins SET previous_plan_id=? WHERE plan_id=?",id,ids.get(0));
            result=new ConfirmResult(ids,null,null);
        }
        jdbc.update("UPDATE plan_imports SET confirmed_result=?,status='CONFIRMED' WHERE id=?",encode(result),draft.id());
        return Map.of("id",id,"pending",base.sender()!=null,"planIds",result.planIds());
    }

    private void preservePause(String id) {
        reminders.setReminderEnabled(id,true);
        reminders.pausePlan(id);
    }

    private String code() {
        String alphabet="ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; StringBuilder b=new StringBuilder();
        for(int i=0;i<16;i++) b.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return b.toString();
    }
    private void validatePlans(List<Candidate> plans) { validatePlans(plans,null); }
    private void validatePlans(List<Candidate> plans, LocalDate originalStart) {
        if(plans==null || plans.isEmpty() || plans.size()>12) throw invalid("每次请确认1至12个药品");
        for(Candidate p:plans) {
            try {
                LocalDate start=LocalDate.parse(p.startDate());
                if((start.isBefore(LocalDate.now()) && !start.equals(originalStart)) || start.isAfter(LocalDate.now().plusYears(2))) throw invalid("开始日期须为今天起两年内");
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
    private void validateInventory(List<Candidate> plans) {
        for (int i = 0; i < plans.size(); i++) {
            Candidate plan = plans.get(i);
            String label = "第 " + (i + 1) + " 种药品「" + plan.medicineName() + "」";
            var missing = new ArrayList<String>();
            if (plan.packageSize() == null) missing.add("每盒／袋规格");
            if (blank(plan.quantityUnit()) == null) missing.add("计量单位");
            if (plan.packageCount() == null) missing.add("盒／袋数");
            if (blank(plan.expiryDate()) == null) missing.add("有效期");
            if (!missing.isEmpty()) throw invalid(label + "请补录" + String.join("、", missing));
            if (plan.packageCount() < 1 || plan.packageCount() > 1000) throw invalid(label + "盒／袋数须为 1 至 1000");
            if (plan.packageSize().signum() <= 0 || plan.packageSize().scale() > 2
                || stockTotal(plan).compareTo(new java.math.BigDecimal("100000")) > 0) {
                throw invalid(label + "规格须为正数、最多两位小数，且库存合计不超过 100000");
            }
        }
    }

    private java.math.BigDecimal stockTotal(Candidate plan) {
        return plan.packageSize().multiply(java.math.BigDecimal.valueOf(plan.packageCount()));
    }

    private Map<String,Object> invitation(User user,String code,boolean lock) {
        if(code==null || !code.matches("[A-Z2-9]{16}")) throw missing();
        var rows=jdbc.queryForList("SELECT * FROM plan_invitations WHERE invite_code=? AND (recipient_user_id=? OR (recipient_user_id IS NULL AND recipient_username=?))"+(lock?" FOR UPDATE":""),code,user.getId(),user.getUsername());
        if(rows.isEmpty()) throw missing(); var invite=rows.get(0);
        if (invite.get("closed_status") != null) throw invalid("计划已拒绝或已撤回");
        Object rawExpiry=invite.get("expires_at");
        LocalDateTime expiry=rawExpiry instanceof LocalDateTime value?value:((Timestamp)rawExpiry).toLocalDateTime();
        if(expiry.isBefore(LocalDateTime.now()) && invite.get("accepted_by")==null) throw missing();
        if(invite.get("accepted_by")!=null && !user.getId().equals(invite.get("accepted_by"))) throw missing();
        return invite;
    }
    @Transactional
    public void closeInvitation(User user, String key, boolean withdraw) {
        String action = withdraw ? "REVOKED" : "REJECTED";
        String filter = withdraw ? "id=? AND provider_user_id=?" : "invite_code=? AND recipient_user_id=?";
        int changed = jdbc.update("""
            UPDATE plan_invitations SET closed_status=? WHERE delivery='AUTHORIZATION'
              AND accepted_by IS NULL AND closed_status IS NULL AND expires_at>CURRENT_TIMESTAMP AND
            """ + filter, action, key, user.getId());
        if (changed != 1) throw missing();
        audit.record(user, "PLAN_" + action, "计划邀请", withdraw ? key : invitationId(key), "SUCCESS", Map.of());
    }

    private String invitationId(String code) {
        return jdbc.queryForObject("SELECT id FROM plan_invitations WHERE invite_code=?",String.class,code);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> preview(User user,String code) {
        var invite=invitation(user,code,false);validateProvider(invite);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("providerName",invite.get("provider_name"));
        result.put("codeType",invite.get("code_type"));
        result.put("expiresAt",invite.get("expires_at").toString());
        result.put("plans",decode(invite.get("plans_json").toString(),List.class));
        result.put("accepted",invite.get("accepted_by")!=null);
        // 投递方式与指定档案：授权直发时前端据此预选档案，并说明"对方为你建立"
        result.put("delivery",invite.get("delivery"));
        if (invite.get("base_plan_id")!=null) {
            result.put("changeKind",invite.get("change_kind"));
            result.put("before",decode(invite.get("before_json").toString(),Map.class));
            var current=history.plan(invite.get("target_profile_id").toString(),invite.get("base_plan_id").toString());
            if(current==null || !profiles.isPersonalProfile(user,invite.get("target_profile_id").toString())) throw missing();
            result.put("currentStatus",current.get("statusLabel"));
            if (!"REPLACE".equals(invite.get("change_kind")))
                result.put("startReminder","ACTIVE".equals(current.get("historyStatus")));
        }
        result.put("targetProfileId",invite.get("target_profile_id"));
        // 发送人选择的提醒方式：接收页据此说明"接收后是否立即提醒"
        result.putIfAbsent("startReminder",startReminderOf(invite));
        return result;
    }
    @Transactional
    public ConfirmResult accept(User user,String code,AcceptRequest request) {
        if(!request.confirmed()) throw invalid("请先确认接收计划");
        var invite=invitation(user,code,true);
        if(!profiles.isPersonalProfile(user,request.profileId())) throw missing();
        /*
         * 授权直发的计划已经绑定接收档案：换一份档案接收，等于把"给李大爷的计划"
         * 落到了别人名下。这种偏移没有正当场景，直接拒绝。
         */
        Object boundProfile=invite.get("target_profile_id");
        if(boundProfile!=null && !boundProfile.toString().equals(request.profileId()))
            throw invalid("该计划已指定接收档案，请从消息通知进入核对");
        if(invite.get("accepted_result")!=null) {
            if(!request.profileId().equals(invite.get("accepted_profile_id"))) throw invalid("用药计划码已用于另一个档案");
            return decode(invite.get("accepted_result").toString(),ConfirmResult.class);
        }
        validateProvider(invite);
        String kind=(String)invite.get("change_kind");
        String providerId=invite.get("provider_user_id").toString();
        if (kind==null || "REPLACE".equals(kind)) {
            /*
             * 照护人按照获授的 ADD_OTC_REMINDER 权限代录/直发计划时，接收人确认的是
             * 照护人已获授权的动作，不再要求被照护人另行取得「自行修改」例外授权；
             * 若计划是本人给自己建的（providerId == 自己），仍需本人具备创建权限。
             */
            boolean ownAdd = profiles.hasPermission(user, request.profileId(), "ADD_OTC_REMINDER");
            boolean providerAdd = !providerId.equals(user.getId())
                && profiles.hasPermissionForUser(providerId, request.profileId(), "ADD_OTC_REMINDER");
            if (!ownAdd && !providerAdd) {
                if ("AUTHORIZATION".equals(invite.get("delivery")))
                    throw invalid("代录授权已失效，请重新核对授权");
                profiles.requirePermission(user, request.profileId(), "ADD_OTC_REMINDER");
            }
        }
        Publication base=null;
        if (kind!=null) {
            base=requireBase(providerId,request.profileId(),
                invite.get("base_plan_id").toString(),((Number)invite.get("base_revision")).intValue());
            if (!user.getId().equals(base.recipient())) throw missing();
        }
        List<Candidate> plans;
        try { plans=json.readValue(invite.get("plans_json").toString(),new TypeReference<List<Candidate>>(){}); }
        catch(Exception e) { throw new IllegalStateException(e); }
        boolean startReminder=startReminderOf(invite);
        ConfirmResult result;
        if ("EDIT".equals(kind)) {
            var next=plans.get(0);
            // 校验这条邀请的实际发起人（可能是照护人，也可能是档案本人）当前仍有对应权限
            requireSenderPermissions(providerId, request.profileId(), base, next, false);
            validateChange(base,next,false);
            schedule.applyRevision(user,reminders.findPlan(base.id()),next);
            result=new ConfirmResult(List.of(base.id()),null,null);
        } else {
            if ("MEDICINE".equals(kind)) {
                requireSenderPermissions(providerId, request.profileId(), base, plans.get(0), true);
                validateChange(base,plans.get(0),true);
                startReminder=base.enabled() && !base.paused();
            } else {
                validatePlans(plans);
                validateInventory(plans);
            }
            if (base!=null) terminate(user,base,"REPLACE");
            result=new ConfirmResult(createPlans(user,request.profileId(),plans,invite.get("source_id").toString(),invite,startReminder),null,null);
            for (String planId : result.planIds()) {
                if (base!=null) {
                    jdbc.update("UPDATE plan_origins SET previous_plan_id=? WHERE plan_id=?",base.id(),planId);
                    jdbc.update("UPDATE medication_plans SET shared_by=? WHERE id=?",base.sender(),planId);
                    if ("MEDICINE".equals(kind) && base.paused()) preservePause(planId);
                }
                if (startReminder && jdbc.queryForList("SELECT id FROM reminder_tasks WHERE plan_id=? AND status='PENDING' AND scheduled_at>?",
                    planId, LocalDateTime.now()).isEmpty()) throw invalid("计划没有未来服药时间，请核对后重新发送");
            }
        }
        jdbc.update("UPDATE plan_invitations SET accepted_by=?,accepted_profile_id=?,accepted_result=? WHERE id=?",user.getId(),request.profileId(),encode(result),invite.get("id"));
        audit.record(user,"FAMILY_OTC_CODE_ACCEPT","用药计划码",invite.get("id").toString(),"SUCCESS",Map.of("profileId",request.profileId(),"plans",result.planIds().size()));
        return result;
    }
    /** 兼容 MySQL TINYINT 与 H2 BOOLEAN；缺列或空值按开启处理（历史数据行为） */
    private static boolean startReminderOf(Map<String,Object> row) {
        Object value=row.get("start_reminder");
        if(value==null) return true;
        if(value instanceof Boolean bool) return bool;
        if(value instanceof Number number) return number.intValue()!=0;
        String text=String.valueOf(value);
        return !"0".equals(text) && !"false".equalsIgnoreCase(text);
    }
    private void validateProvider(Map<String,Object> invite) {
        if(!"FAMILY_OTC".equals(invite.get("code_type"))) throw missing();
        String provider=invite.get("provider_user_id").toString();
        Integer active=jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE' AND closed_at IS NULL",Integer.class,provider);
        if(active==null || active!=1) throw missing();
        if ("EDIT".equals(invite.get("change_kind"))) return;
        try { for(Candidate p:json.readValue(invite.get("plans_json").toString(),new TypeReference<List<Candidate>>(){})) findAllowedPublishedMedicine(p); }
        catch(com.fasterxml.jackson.core.JsonProcessingException e) {throw new IllegalStateException(e);}
    }
    private List<String> createPlans(User user,String profileId,List<Candidate> plans,String sourceId,Map<String,Object> invite,boolean startReminder) {
        jdbc.queryForList("SELECT id FROM medication_profiles WHERE id=? FOR UPDATE",profileId);
        List<String> ids=new ArrayList<>();
        for(Candidate p:plans) {
            String provider=invite==null?user.getId():invite.get("provider_user_id").toString();
            String medicineId=resolveMedicine(user,p);
            LocalDate start=LocalDate.parse(p.startDate()),end=start.plusDays(p.durationDays()-1L);
            planConflicts.requireNoOverlap(profileId, medicineId, p.medicineName(),
                start, p.durationDays(), p.intervalDays(), p.times(), null);
            String planId=UUID.randomUUID().toString();
            String rule=encode(Map.of("times",p.times(),"intervalDays",p.intervalDays(),"durationDays",p.durationDays()));
            String source=invite==null && profiles.isPersonalProfile(user,profileId)?"SELF_OTC":"GUARDIAN_OTC";
            // 初次按用户确认的规格和盒数逐盒登记，后续编辑独立维护各盒。
            String doseUnit=blank(p.doseUnit())==null?null:p.doseUnit().trim();
            String quantityUnit=p.quantityUnit().trim();
            var quantity = stockTotal(p);
            LocalDate expiry=blank(p.expiryDate())==null?null:LocalDate.parse(p.expiryDate().trim());
            reminders.insertPlan(planId,profileId,medicineId,source,user.getId(),p.dosageText(),
                p.doseAmount(),doseUnit,"每"+p.intervalDays()+"天，服药日"+p.times().size()+"次",
                quantity,quantity,quantityUnit,rule,start,end,expiry);
            jdbc.update("UPDATE medication_plans SET package_size=?,package_count=? WHERE id=?", p.packageSize(), p.packageCount(), planId);
            stock.initBoxes(planId,medicineId,p.packageCount(),p.packageSize(),quantityUnit,expiry);
            /*
             * 未勾选「立即开启提醒」时只落计划，不生成任何剂次：
             * 没有待服任务的计划不会触发提醒，用户在计划列表里开启时再按 schedule_rule 排期。
             */
            if(!startReminder) reminders.setReminderEnabled(planId,false);
            else for(int day=0;day<p.durationDays();day+=p.intervalDays()) for(String time:p.times()) {
                LocalDateTime at=LocalDateTime.of(start.plusDays(day),LocalTime.parse(time)); boolean past=!at.isAfter(LocalDateTime.now());
                if (past && invite!=null && invite.get("base_plan_id")!=null) continue;
                String task=reminders.upsertTask(planId,at,past?"SKIPPED":"PENDING");
                if(past) reminders.insertRecord(UUID.randomUUID().toString(),task,"SKIPPED",p.medicineName(),user.getId(),"USER","计划确认时该时间点已过");
            }
            jdbc.update("INSERT INTO plan_origins(plan_id,source_id,invitation_id,provided_by,provided_name,institution_name,confirmed_by) VALUES(?,?,?,?,?,?,?)",
                planId,sourceId,invite==null?null:invite.get("id"),provider,invite==null?user.getDisplayName():invite.get("provider_name"),null,user.getId());
            alerts.inventoryChanged(planId,LocalDate.now());
            audit.record(user,"PLAN_IMPORT_CONFIRM","用药计划",planId,"SUCCESS",Map.of("sourceId",sourceId,"sourceType",source,"startReminder",startReminder));
            ids.add(planId);
        }
        return ids;
    }
    private String resolveMedicine(User user,Candidate p) {
        String published=findAllowedPublishedMedicine(p);
        if(published!=null) return published;
        var existing=jdbc.queryForList("SELECT id FROM medicines WHERE status='DRAFT' AND created_by=? AND display_name=?",user.getId(),p.medicineName().trim());
        if(!existing.isEmpty()) return existing.get(0).get("id").toString();
        // 目录外药品先落到 DRAFT 占位分类（默认首个 OTC 分类），不对外发布；
        // 管理员在后台发布时可校正处方药/非处方药分类，计划本身只依赖药名与用法。
        var categories=jdbc.queryForList("SELECT id,active_version FROM medicine_categories WHERE category_type='OTC' AND status='ACTIVE' ORDER BY id LIMIT 1");
        if(categories.isEmpty()) throw invalid("请管理员先维护药品分类");
        String id=UUID.randomUUID().toString();var category=categories.get(0);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?,?,?,'DRAFT',?)",id,p.medicineName().trim(),p.medicineName().trim(),category.get("id"),category.get("active_version"),user.getId());
        return id;
    }
    private String findAllowedPublishedMedicine(Candidate p) {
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
            // 处方药与非处方药都允许录入；特殊/管控药品仍在上方拦截，必须走证明复核流程
            if(!Set.of("OTC","PRESCRIPTION").contains(kind)) throw invalid("该药品分类不支持直接录入，请先联系管理员维护药品资料");
            return m.get("id").toString();
        }
        if(blank(p.medicineId())!=null) throw invalid("所选药品不存在或未发布");
        if(!p.customOtcConfirmed()) throw invalid("目录外药品需要先核对药品名称与原始资料");
        return null;
    }
    private String blank(String s) { return s==null||s.isBlank()?null:s; }
    private List<Map<String,Object>> fields(List<Map<String,Object>> rows,String... names) {
        return rows.stream().map(row->{ Map<String,Object> value=new LinkedHashMap<>(); for(String name:names) value.put(name,row.get(name)); return value; }).toList();
    }
    public record PendingInvitation(String id, String code, String providerName, boolean change,
                                    LocalDateTime createdAt) { }

    // 待办直接来自邀请表。通知隐藏后仍可进入原预览页，由预览、接收接口再次核对授权与目标档案。
    public List<PendingInvitation> pendingInvitations(User user) {
        return jdbc.query("""
            SELECT id, invite_code, provider_name, base_plan_id, created_at
              FROM plan_invitations
             WHERE recipient_user_id=? AND delivery='AUTHORIZATION'
               AND accepted_by IS NULL AND closed_status IS NULL AND expires_at>CURRENT_TIMESTAMP
             ORDER BY created_at DESC, id DESC
            """, (rs, i) -> new PendingInvitation(rs.getString("id"), rs.getString("invite_code"),
                rs.getString("provider_name"), rs.getString("base_plan_id") != null,
                rs.getObject("created_at", LocalDateTime.class)), user.getId());
    }

    public List<Map<String,Object>> planCodes(User user) {
        var rows=jdbc.queryForList("SELECT id,invite_code AS `inviteCode`,code_type AS `codeType`,recipient_username AS `recipientUsername`,provider_name AS `providerName`,expires_at AS `expiresAt`,accepted_by IS NOT NULL AS accepted,created_at AS `createdAt`,plans_json AS `plansJson` FROM plan_invitations WHERE provider_user_id=? ORDER BY created_at DESC LIMIT 100",user.getId());
        var result=fields(rows,"id","inviteCode","codeType","recipientUsername","providerName","expiresAt","accepted","createdAt");
        for(int i=0;i<result.size();i++) result.get(i).put("plans",decode(rows.get(i).get("plansJson").toString(),List.class));
        return result;
    }
    public Map<String,Object> origin(User user,String planId) {
        var plans=jdbc.queryForList("SELECT profile_id FROM medication_plans WHERE care_pending=0 AND id=?",planId);
        if(plans.isEmpty()) throw missing(); profiles.requirePermission(user,plans.get(0).get("profile_id").toString(),"VIEW_REMINDERS");
        var rows=jdbc.queryForList("""
            SELECT o.source_id AS `sourceId`,o.provided_name AS `providedName`,
                o.confirmed_at AS `confirmedAt`,s.source_type AS `sourceType`,s.original_text AS `originalText`,
                s.model_name AS `modelName`,s.image_mime IS NOT NULL AS `imageAvailable`
            FROM plan_origins o JOIN plan_imports s ON s.id=o.source_id WHERE o.plan_id=?
            """,planId);
        Map<String,Object> result=new LinkedHashMap<>(); if(!rows.isEmpty()) {
            result.putAll(fields(rows,"sourceId","providedName","confirmedAt","sourceType","originalText","modelName","imageAvailable").get(0));
            result.put("originalText",readOriginal(result.get("originalText")));
        }
        result.put("operations",fields(jdbc.queryForList("SELECT l.action,l.created_at AS `createdAt`,u.display_name AS `actorName` FROM audit_logs l LEFT JOIN users u ON u.id=l.actor_id WHERE l.resource_id=? ORDER BY l.created_at DESC LIMIT 30",planId),"action","createdAt","actorName"));
        result.put("note",rows.isEmpty()?"该计划为原有录入记录，暂无关联原始资料":"计划内容由录入者核对确认；模型识别结果不等同于医生医嘱");
        return result;
    }
    public ImageValue image(User user,String id) {
        var rows=jdbc.queryForList("SELECT owner_id,purpose,image_data,image_mime FROM plan_imports WHERE id=?",id);
        if(rows.isEmpty()) throw missing();var row=rows.get(0);
        boolean allowed=user.getId().equals(row.get("owner_id"));
        if(!allowed) {
            var targets=jdbc.queryForList("SELECT p.profile_id FROM plan_origins o JOIN medication_plans p ON p.id=o.plan_id WHERE o.source_id=?",id);
            allowed=targets.stream().anyMatch(t->profiles.hasPermission(user,t.get("profile_id").toString(),"VIEW_REMINDERS"));
        }
        if(!allowed || row.get("image_data")==null) throw missing();
        return new ImageValue((byte[])row.get("image_data"),row.get("image_mime").toString());
    }
}
