package com.example.medremind;

import com.example.medremind.ai.PlanExtractionClient;
import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.SmsGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 家属发起照护申请 → 档案主人凭码审批 → 按授权关系直发用药计划 → 对方确认后生成提醒。
 *
 * 这条链路把三处原本分开的能力串在一起，任何一处少校验都会变成"家属能自助拿到对老人档案的写权限"，
 * 因此断言不只看接口是否 200，还要看关系、授权码、通知与提醒任务的实际落库结果。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:carerequest;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class CareRequestPlanShareTests {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired com.example.medremind.service.CryptoService crypto;
    @MockitoBean PlanExtractionClient extraction;
    @MockitoBean SmsGateway sms;

    User liEr;
    User liDaYe;
    String profileId;
    String secondProfileId;
    String medicine;

    private void hideInbox(User recipient) throws Exception {
        var ids = jdbc.queryForList("SELECT id FROM user_notifications WHERE user_id=? AND deleted_at IS NULL",
            String.class, recipient.getId());
        assertTrue(!ids.isEmpty());
        mvc.perform(post("/api/v1/notifications/delete").header("Authorization", token(recipient))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("ids", ids))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
    }

    @BeforeEach void prepare() {
        for (String role : List.of("USER", "ADMIN")) {
            if (!roles.existsById(role)) roles.save(new Role(role, role));
        }
        liEr = user("李二");
        liDaYe = user("李大爷");
        profileId = profile(liDaYe);
        secondProfileId = profile(liDaYe);

        String category = UUID.randomUUID().toString();
        medicine = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("""
            INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by)
            VALUES(?,?,?,?,1,'PUBLISHED',?)
            """, medicine, "测试药品" + medicine, "测试药品" + medicine, category, liEr.getId());
    }

    /* ------------------------------- 主链路 ------------------------------- */

    @Test void seniorWithEffectiveCareDoesNotGetPrompted() throws Exception {
        jdbc.update("UPDATE users SET account_birth=? WHERE id=?",
            crypto.encrypt(LocalDate.now().minusYears(80).toString()),liDaYe.getId());
        approve(createRequest().get("id").asText(),profileId,false);
        mvc.perform(get("/api/v1/me/age").header("Authorization",token(liDaYe))).andExpect(status().isOk())
            .andExpect(jsonPath("$.kind").value("SENIOR")).andExpect(jsonPath("$.prompt").doesNotExist());
    }

    @Test void guardianAndChildOnlyShareTheConfirmedProfileAfterSeparateApproval() throws Exception {
        String guardianHash=crypto.lookupHash(MemberFixture.phone());
        String childHash=crypto.lookupHash(MemberFixture.phone());
        String dob=crypto.encrypt(LocalDate.now().minusYears(11).toString());
        jdbc.update("UPDATE users SET phone_hash=? WHERE id=?",guardianHash,liEr.getId());
        jdbc.update("UPDATE users SET account_birth=?,phone_hash=? WHERE id=?",dob,childHash,liDaYe.getId());
        String request=createRequest().get("id").asText();
        String endpoint="/api/v1/family/care-requests/"+request+"/approve";
        String body=json.writeValueAsString(Map.of("profileId",profileId,"allowPlanCreation",false));
        mvc.perform(post(endpoint).header("Authorization",token(liDaYe)).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        String consentId=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO guardian_consents(id,subject_hash,active_key,child_id,child_mask,birth_cipher,
             guardian_hash,guardian_id,basis,consent_scope,state,requested_at,expires_at)
            VALUES(?,?,?,?,'***',?,?,?,'DEMO','MINOR_REGISTRATION_V1','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
            """,consentId,childHash,childHash,liDaYe.getId(),dob,guardianHash,liEr.getId());
        assertEquals(0,count("SELECT COUNT(*) FROM family_relations WHERE profile_id=?",profileId));
        approve(request,profileId,false);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM family_relations WHERE profile_id=? AND related_user_id=?",Integer.class,profileId,liEr.getId()));
        assertEquals(0,count("SELECT COUNT(*) FROM family_relations WHERE profile_id=?",secondProfileId));
        assertEquals(2,count("SELECT COUNT(*) FROM medication_profiles WHERE owner_user_id=?",liDaYe.getId()));
        assertTrue(profileRows(liEr).toString().contains(profileId));
        assertTrue(profileRows(liDaYe).toString().contains(profileId));
        mvc.perform(post("/api/v1/me/guardian-consents/"+consentId).header("Authorization",token(liEr))
            .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"WITHDRAW\"}")).andExpect(status().isOk());
        assertTrue(profileRows(liEr).isEmpty());
        assertTrue(profileRows(liDaYe).toString().contains(profileId));
        mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        assertEquals(1,count("SELECT COUNT(*) FROM family_relations WHERE profile_id=?",profileId));
    }

    @Test void careRequestApprovalThenPlanShareNeedsRecipientConfirmation() throws Exception {
        JsonNode request = createRequest();
        String requestId = request.get("id").asText();
        String code = request.get("requestCode").asText();
        assertTrue(code.startsWith("CARE-"), "内部处置标识应带 CARE- 前缀，便于与 FAM- 邀请码区分");
        assertEquals("PENDING", request.get("status").asText());

        // 消息只负责把人带到审批页：正文里不能再出现任何码，老人不需要抄写或粘贴
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE user_id=? AND title LIKE '%申请照护%'",
            liDaYe.getId()), "被申请人应收到一条照护申请通知");
        String body = jdbc.queryForObject(
            "SELECT body FROM user_notifications WHERE user_id=? AND title LIKE '%申请照护%'", String.class, liDaYe.getId());
        assertTrue(body.contains("无需输入任何码"), "通知正文应说明点开即可授权：实际=" + body);
        assertTrue(!body.contains(code), "通知正文不应再暴露申请码：实际=" + body);

        hideInbox(liDaYe);
        mvc.perform(get("/api/v1/family/care-requests").header("Authorization", token(liDaYe)))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("PENDING"));
        // 内部标识仍要能定位这条申请（消息链接用它），但只有被申请人能读
        mvc.perform(get("/api/v1/family/care-requests/by-code/" + code).header("Authorization", token(liEr)))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/family/care-requests/by-code/" + code).header("Authorization", token(liDaYe)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.requesterName").value("李二"))
            .andExpect(jsonPath("$.relationType").value("CHILD"));

        approve(requestId, profileId, true);

        String relationId = jdbc.queryForObject(
            "SELECT id FROM family_relations WHERE profile_id=? AND related_user_id=?",
            String.class, profileId, liEr.getId());
        List<String> codes = jdbc.queryForList(
            "SELECT permission_code FROM care_authorizations WHERE family_relation_id=? AND revoked_at IS NULL",
            String.class, relationId);
        assertTrue(codes.containsAll(List.of("VIEW_PROFILE", "VIEW_REMINDERS", "ADD_OTC_REMINDER")),
            "勾选代建计划后应写入 ADD_OTC_REMINDER");
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE user_id=? AND title='照护申请已通过'",
            liEr.getId()), "申请人应收到审批结果");

        // 授权码要随档案列表下发，小程序据此列出「已授权的家人」
        JsonNode listed = body(mvc.perform(get("/api/v1/medication-profiles").header("Authorization", token(liEr)))
            .andExpect(status().isOk())
            .andReturn());
        JsonNode target = null;
        for (JsonNode item : listed) {
            if (profileId.equals(item.get("id").asText())) target = item;
        }
        assertTrue(target != null, "被授权的档案应出现在申请人的档案列表中");
        assertTrue(target.get("authorizations").toString().contains("ADD_OTC_REMINDER"),
            "档案列表要下发授权码，前端才能列出可代建计划的家人");

        // 李二代录计划，按档案直发：不需要对方用户名
        JsonNode sent = sendPlan(profileId);
        assertEquals("AUTHORIZATION", sent.get("delivery").asText());
        assertEquals("李大爷", sent.get("recipientName").asText());
        String planCode = sent.get("inviteCode").asText();

        /*
         * 关系卡上的「已发送的用药计划」：发送后立刻可见，状态是待接收。
         * 这条信息只能出现在照护人视角，被照护人那边看到的是照护人资料。
         */
        JsonNode sentPlans = relationOf(liEr, profileId).get("sentPlans");
        assertEquals(1, sentPlans.size(), "关系卡应显示刚发送的计划");
        assertEquals("PENDING", sentPlans.get(0).get("status").asText());
        assertEquals(1, sentPlans.get(0).get("planCount").asInt());
        assertTrue(sentPlans.get(0).get("medicineNames").get(0).asText().startsWith("测试药品"),
            "应下发药名供关系卡展示");
        assertTrue(sentPlans.get(0).get("startReminder").asBoolean(), "发送时选择开启提醒要回显");

        assertEquals(profileId, jdbc.queryForObject(
            "SELECT target_profile_id FROM plan_invitations WHERE invite_code=?", String.class, planCode));
        assertEquals("AUTHORIZATION", jdbc.queryForObject(
            "SELECT delivery FROM plan_invitations WHERE invite_code=?", String.class, planCode));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM reminder_tasks t
              JOIN medication_plans p ON p.id = t.plan_id
             WHERE p.profile_id = ?
            """, profileId), "发送阶段不能创建任何提醒：必须等接收方确认");
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE user_id=? AND title LIKE '%为你建立了一份用药计划%'",
            liDaYe.getId()), "接收方应收到计划通知");

        hideInbox(liDaYe);
        mvc.perform(get("/api/v1/plan-invitations/pending").header("Authorization", token(liDaYe)))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value(planCode));
        mvc.perform(get("/api/v1/plan-invitations/pending").header("Authorization", token(liEr)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/plan-invitations/" + planCode).header("Authorization", token(liDaYe)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.delivery").value("AUTHORIZATION"))
            .andExpect(jsonPath("$.targetProfileId").value(profileId));

        // 换一份档案接收会被拒：计划已绑定接收档案
        mvc.perform(post("/api/v1/plan-invitations/" + planCode + "/accept")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", secondProfileId, "confirmed", true))))
            .andExpect(status().isBadRequest());

        JsonNode accepted = body(mvc.perform(post("/api/v1/plan-invitations/" + planCode + "/accept")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "confirmed", true))))
            .andExpect(status().isOk())
            .andReturn());
        String planId = accepted.get("planIds").get(0).asText();
        mvc.perform(get("/api/v1/plan-invitations/pending").header("Authorization", token(liDaYe)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        // 2 天 × 每天 1 次：确认之后才真正排期
        assertEquals(2, count("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?", planId));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_plans WHERE id=?", planId));

        assertEquals("ACCEPTED", relationOf(liEr, profileId).get("sentPlans").get(0).get("status").asText(),
            "对方接收后，关系卡上的状态应变为已接收");
    }

    /**
     * 照护人查看被照护人的计划详情与服药记录。
     *
     * 默认授权含 VIEW_PROFILE / VIEW_REMINDERS / VIEW_MEDICATION_RECORDS：
     * 计划本身的用法、时间、起止可读，服药记录作为只读能力也一并默认可读；
     * 代记服药、代录/删提醒等写操作仍需逐项单独授权。
     * 这条用例同时锁住"按档案 id 查，而不是按当前登录账号的当前档案查"——
     * 被照护人的档案可能不在照护人的切换列表里。
     */
    @Test void caregiverCanReadSharedPlanDetailsAndMedicationRecords() throws Exception {
        JsonNode request = createRequest();
        approve(request.get("id").asText(), profileId, true);
        String planCode = sendPlan(profileId).get("inviteCode").asText();
        JsonNode accepted = body(mvc.perform(post("/api/v1/plan-invitations/" + planCode + "/accept")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "confirmed", true))))
            .andExpect(status().isOk())
            .andReturn());
        String planId = accepted.get("planIds").get(0).asText();

        mvc.perform(get("/api/v1/reminders/plan-history")
                .param("profileId", profileId)
                // PLANS 是"全部未删除计划"（含正在提醒的），ALL 只覆盖已结束/暂停等历史态
                .param("status", "PLANS")
                .header("Authorization", token(liEr)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(planId));

        mvc.perform(get("/api/v1/reminders/plan-history/" + planId)
                .header("Authorization", token(liEr)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(planId))
            .andExpect(jsonPath("$.canViewRecords").value(true))
            .andExpect(jsonPath("$.records").exists());

        // 没有任何照护关系的账号，按同一份计划 id 只能得到 404，不能借 id 探测别家数据
        User stranger = user("王五");
        mvc.perform(get("/api/v1/reminders/plan-history/" + planId)
                .header("Authorization", token(stranger)))
            .andExpect(status().isNotFound());
    }

    /** 取照护人视角下某份档案的关系行，避免测试里重复写列表查找 */
    private JsonNode relationOf(User viewer, String profileId) throws Exception {
        JsonNode rows = body(mvc.perform(get("/api/v1/family/relations")
                .header("Authorization", token(viewer)))
            .andExpect(status().isOk()).andReturn());
        for (JsonNode row : rows) {
            if (profileId.equals(row.get("profileId").asText())) return row;
        }
        throw new AssertionError("未找到档案 " + profileId + " 的关系行");
    }

    /* ------------------------------ 权限边界 ------------------------------ */

    @Test void sendingWithoutPlanPermissionIsRejected() throws Exception {
        JsonNode request = createRequest();
        // 审批时不勾选「代建计划」：只给查看权限
        approve(request.get("id").asText(), profileId, false);

        String relationId = jdbc.queryForObject(
            "SELECT id FROM family_relations WHERE profile_id=? AND related_user_id=?",
            String.class, profileId, liEr.getId());
        List<String> codes = jdbc.queryForList(
            "SELECT permission_code FROM care_authorizations WHERE family_relation_id=? AND revoked_at IS NULL",
            String.class, relationId);
        assertTrue(codes.containsAll(List.of("VIEW_PROFILE", "VIEW_REMINDERS", "VIEW_MEDICATION_RECORDS")),
            "默认授权应含只读的服药记录查看");
        assertTrue(!codes.contains("ADD_OTC_REMINDER"), "未勾选时不得写入代建权限");

        mvc.perform(post("/api/v1/plan-imports/manual")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("familyMode", true, "text", "虚构原始用药说明"))))
            .andExpect(status().isOk());
        String draftId = jdbc.queryForObject(
            "SELECT id FROM plan_imports WHERE owner_id=? ORDER BY created_at DESC LIMIT 1",
            String.class, liEr.getId());

        mvc.perform(post("/api/v1/plan-imports/" + draftId + "/confirm")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed", true, "targetProfileId", profileId,
                    "plans", List.of(plan())))))
            .andExpect(status().isNotFound());
    }

    @Test void cannotSendPlanToOwnProfile() throws Exception {
        String ownProfile = profile(liEr);
        mvc.perform(post("/api/v1/plan-imports/manual")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("familyMode", true, "text", "虚构原始用药说明"))))
            .andExpect(status().isOk());
        String draftId = jdbc.queryForObject(
            "SELECT id FROM plan_imports WHERE owner_id=? ORDER BY created_at DESC LIMIT 1",
            String.class, liEr.getId());

        mvc.perform(post("/api/v1/plan-imports/" + draftId + "/confirm")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed", true, "targetProfileId", ownProfile,
                    "plans", List.of(plan())))))
            .andExpect(status().isBadRequest());
    }

    @Test void onlyTargetCanApproveAndRejectLeavesNoAuthorization() throws Exception {
        JsonNode request = createRequest();
        String id = request.get("id").asText();

        mvc.perform(post("/api/v1/family/care-requests/" + id + "/approve")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "allowPlanCreation", true))))
            .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/family/care-requests/" + id + "/reject")
                .header("Authorization", token(liDaYe)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("REJECTED"));

        assertEquals(0, count("SELECT COUNT(*) FROM family_relations WHERE profile_id=?", profileId));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM care_authorizations ca
              JOIN family_relations fr ON fr.id = ca.family_relation_id
             WHERE fr.profile_id = ?
            """, profileId));
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE user_id=? AND title='照护申请未通过'",
            liEr.getId()));

        // 已处理的申请不能再审批
        mvc.perform(post("/api/v1/family/care-requests/" + id + "/approve")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "allowPlanCreation", true))))
            .andExpect(status().isConflict());
    }

    @Test void duplicateRequestReturnsThePendingOne() throws Exception {
        JsonNode first = createRequest();
        JsonNode second = createRequest();
        assertEquals(first.get("id").asText(), second.get("id").asText(),
            "重复提交应回到同一条待处理申请，不能刷出一串码");
        assertEquals(1, count("SELECT COUNT(*) FROM care_requests WHERE requester_id=?", liEr.getId()));
    }

    /* --------------------------- 附带代写的用药档案 --------------------------- */

    private String sourceWithReminders() {
        jdbc.update("UPDATE medication_profiles SET status='ARCHIVED' WHERE owner_user_id=?", liDaYe.getId());
        String source = dependentProfile(liEr, "家人的用药档案", "家人");
        String plan = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,source_type,start_date,end_date,
                schedule_rule,dosage_text,remaining_quantity,quantity_unit)
            VALUES(?,?,?,?,'ACTIVE','GUARDIAN_OTC',?,?,'{"times":["09:00"],"intervalDays":1,"durationDays":5}',?,12,'片')
            """, plan, source, medicine, liEr.getId(), LocalDate.now().minusDays(2),
            LocalDate.now().plusDays(2), crypto.encrypt("测试用法"));
        for (int offset : List.of(-2,-1,1,2)) {
            jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,?)",
                UUID.randomUUID().toString(), plan, LocalDate.now().plusDays(offset).atTime(9,0),
                offset == -2 ? "SKIPPED" : "PENDING");
        }
        return source;
    }

    private String choice(String source) throws Exception {
        return body(mvc.perform(get("/api/v1/family/transferable-plans").param("profileId",source)
            .header("Authorization",token(liEr))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].dosage").value("测试用法")).andReturn()).get(0).get("token").asText();
    }

    private JsonNode acceptPlans(JsonNode req, String selected, int expected) throws Exception {
        var result = mvc.perform(post("/api/v1/family/care-requests/" + req.path("id").asText() + "/approve")
            .header("Authorization",token(liDaYe)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("startReminder",req.path("startReminder").asBoolean(),"confirmedPlanTokens",List.of(selected),"allowPlanCreation",false))))
            .andExpect(status().is(expected)).andReturn();
        return body(result);
    }

    private JsonNode sendLater(JsonNode original, String selected) throws Exception {
        return body(mvc.perform(post("/api/v1/family/care-requests/" + original.path("id").asText() + "/plans")
            .header("Authorization",token(liEr)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("startReminder",true,"planTokens",List.of(selected)))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.plansOnly").value(true)).andReturn());
    }

    @Test void bundleRequiresExplicitConfirmationAndTransfersFutureOnlyOnce() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        JsonNode req = createRequest(Map.of("startReminder",true,"offeredProfileId", source, "planTokens", List.of(selected)));
        assertEquals("09:00",req.at("/attachedPlans/0/times/0").asText());
        acceptPlans(req,"wrong",409);
        assertEquals(0,count("SELECT COUNT(*) FROM medication_profiles WHERE source_profile_id=?", source));
        String target = acceptPlans(req,selected,200).path("profileId").asText();
        assertEquals(source, target);
        acceptPlans(req,selected,200);
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE profile_id=? AND remaining_quantity=12",source));
        assertEquals(2,count("""
            SELECT COUNT(DISTINCT scheduled_at) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
            WHERE p.profile_id=? AND t.status='PENDING' AND scheduled_at>=DATEADD('DAY',1,CURRENT_DATE)
            """,source));
        checkList(source,1);
        assertEquals("照护型",profileRows(liEr).get(0).path("relationLabel").asText());
        assertEquals("被照护型",profileRows(liDaYe).get(0).path("relationLabel").asText());
    }

    private void checkList(String id, int total) throws Exception {
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId", id).param("status", "PLANS")
            .header("Authorization", token(liDaYe))).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(total));
    }

    @Test void confirmedTodayAndFutureRespectScheduleAndOriginalIds() throws Exception {
        for (int offset : List.of(0, 3)) {
            String source = sourceWithReminders();
            String plan = jdbc.queryForObject("SELECT id FROM medication_plans WHERE profile_id=?",String.class,source);
            LocalDate start = LocalDate.now().plusDays(offset);
            jdbc.update("""
                UPDATE medication_plans SET start_date=?,end_date=?,reminder_enabled=0,
                schedule_rule='{"times":["23:59"],"intervalDays":2,"durationDays":3}' WHERE id=?
                """,start,start.plusDays(2),plan);
            String selected = choice(source);
            var req = createRequest(Map.of("offeredProfileId",source,"relationType","RELATIVE",
                "startReminder",true,"planTokens",List.of(selected)));
            assertEquals(source,acceptPlans(req,selected,200).path("profileId").asText());
            var tasks = body(mvc.perform(get("/api/v1/reminders").param("profileId",source).param("status","PENDING")
                .header("Authorization",token(liDaYe))).andExpect(status().isOk()).andReturn());
            assertEquals(2,tasks.size());
            assertEquals(plan,tasks.get(0).path("planId").asText());
            assertTrue(tasks.get(0).path("scheduledAt").asText().startsWith(start + "T23:59"));
            assertTrue(tasks.get(1).path("scheduledAt").asText().startsWith(start.plusDays(2) + "T23:59"));
        }
    }

    @Test void twoSelectedPlansStayOnOriginalProfile() throws Exception {
        String source=sourceWithReminders();
        String second=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,source_type,start_date,end_date,
                schedule_rule,dosage_text,reminder_enabled)
            VALUES(?,?,?,?,'ACTIVE','GUARDIAN_OTC',?,?,'{"times":["11:00"],"durationDays":1}',?,0)
            """,second,source,medicine,liEr.getId(),LocalDate.now().plusDays(5),LocalDate.now().plusDays(5),
            crypto.encrypt("另一个疗程"));
        JsonNode choices=body(mvc.perform(get("/api/v1/family/transferable-plans").param("profileId",source)
            .header("Authorization",token(liEr))).andExpect(status().isOk()).andReturn());
        List<String> tokens=List.of(choices.at("/0/token").asText(),choices.at("/1/token").asText());
        var req=createRequest(Map.of("offeredProfileId",source,"planTokens",tokens,"startReminder",true));
        acceptPlans(req,tokens.get(0),409);
        assertEquals(1,count("SELECT COUNT(*) FROM medication_profiles WHERE id=? AND owner_user_id IS NULL",source));
        assertEquals(0,count("SELECT COUNT(*) FROM family_relations WHERE profile_id=?",source));
        mvc.perform(post("/api/v1/family/care-requests/"+req.path("id").asText()+"/approve")
            .header("Authorization",token(liDaYe)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("confirmedPlanTokens",tokens,"startReminder",true))))
            .andExpect(status().isOk());
        checkList(source,2);
        assertEquals(1,count("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",second));
    }

    @Test void newPlanSentAfterProfileApprovalUsesOriginalProfileOnRetry() throws Exception {
        String source=dependentProfile(liEr,"亲属档案","亲属");
        approveOffered(createRequest(Map.of("offeredProfileId",source,"relationType","SPOUSE")).path("id").asText());
        String code=sendPlan(source).get("inviteCode").asText();
        checkList(source,0);
        for (int i=0; i<2; i++) {
            mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",source,"confirmed",true))))
                .andExpect(status().isOk());
        }
        checkList(source,1);
        assertEquals(2,count("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=? AND t.status='PENDING'",source));
    }

    @Test void revokedWriteGrantBlocksNewInvitationAcceptance() throws Exception {
        String source = dependentProfile(liEr,"亲属档案","亲属");
        approveOffered(createRequest(Map.of("offeredProfileId",source)).path("id").asText());
        String code = sendPlan(source).get("inviteCode").asText();
        jdbc.update("UPDATE care_authorizations SET revoked_at=NOW() WHERE granted_by=?",liDaYe.getId());
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",source,"confirmed",true))))
            .andExpect(status().is4xxClientError());
        checkList(source,0);
        assertTrue(!idsOf(profileRows(liEr)).contains(source));
    }

    @Test void newInvitationOnReceivedProfileCanBeRejected() throws Exception {
        String source = dependentProfile(liEr,"亲属档案","亲属");
        approveOffered(createRequest(Map.of("offeredProfileId",source,"relationType","PARENT")).path("id").asText());
        String code = sendPlan(source).get("inviteCode").asText();
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/reject").header("Authorization",token(liDaYe)))
            .andExpect(status().isOk());
        assertEquals("REJECTED",relationOf(liEr,source).at("/sentPlans/0/status").asText());
        checkList(source,0);
    }

    @Test void withdrawnInvitationCannotCreateTasks() throws Exception {
        String source = dependentProfile(liEr,"亲属档案","亲属");
        approveOffered(createRequest(Map.of("offeredProfileId",source)).path("id").asText());
        String code = sendPlan(source).get("inviteCode").asText();
        String id = relationOf(liEr,source).at("/sentPlans/0/id").asText();
        mvc.perform(post("/api/v1/plan-invitations/"+id+"/withdraw").header("Authorization",token(liEr)))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",source,"confirmed",true))))
            .andExpect(status().is4xxClientError());
        checkList(source,0);
    }

    @Test void spouseAcceptsDisabledPlanWithoutPendingTasks() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        var req = createRequest(Map.of("relationType","SPOUSE","offeredProfileId",source,
            "planTokens",List.of(selected),"startReminder",false));
        acceptPlans(req,selected,200);
        checkList(source,1);
        assertEquals(0,count("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=? AND t.status='PENDING'",source));
    }

    @Test void approvedProfileCanReceiveLaterWithoutDuplicatingProfileOrChangingPermissions() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        JsonNode req = createRequest(Map.of("offeredProfileId",source));
        approveOffered(req.get("id").asText());
        String target = source;
        checkList(source,0);
        assertEquals(selected,choice(source));
        JsonNode later = sendLater(req,selected);
        assertEquals(later.get("id"),sendLater(req,selected).get("id"));
        assertEquals(target, acceptPlans(later,selected,200).get("profileId").asText());
        assertEquals(0,count("SELECT COUNT(*) FROM medication_profiles WHERE source_profile_id=?",source));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",target));
        assertEquals(1,count("SELECT COUNT(*) FROM care_authorizations WHERE revoked_at IS NULL AND permission_code='ADD_OTC_REMINDER' AND granted_by=?",liDaYe.getId()));
    }

    @Test void revokingPermissionWhilePendingBlocksTransfer() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        JsonNode req = createRequest(Map.of("offeredProfileId",source));
        approveOffered(req.get("id").asText());
        JsonNode later = sendLater(req,selected);
        jdbc.update("UPDATE care_authorizations SET revoked_at=NOW() WHERE granted_by=?",liDaYe.getId());
        acceptPlans(later,selected,403);
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE status='ACTIVE' AND profile_id=?",source));
    }

    @Test void overlappingPlanBlocksLaterTransferAndRejectLeavesSourceActive() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        JsonNode req = createRequest(Map.of("offeredProfileId",source));
        approveOffered(req.get("id").asText());
        JsonNode later = sendLater(req,selected);
        String target = later.path("profileId").asText();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,status,start_date,end_date)
            VALUES(?,?,?,'ACTIVE',?,?)
            """, UUID.randomUUID().toString(), target, medicine, LocalDate.now(), LocalDate.now().plusDays(1));
        acceptPlans(later,selected,409);
        mvc.perform(post("/api/v1/family/care-requests/" + later.get("id").asText() + "/reject")
            .header("Authorization",token(liDaYe))).andExpect(status().isOk());
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE care_pending=1 AND profile_id=?",source));
        checkList(target,1);
    }

    @Test void changedPlanRollsBackProfileAndAuthorization() throws Exception {
        String source = sourceWithReminders(), selected = choice(source);
        JsonNode req = createRequest(Map.of("offeredProfileId",source,"planTokens",List.of(selected)));
        jdbc.update("UPDATE medication_plans SET dosage_text='changed' WHERE profile_id=?",source);
        acceptPlans(req,selected,409);
        assertEquals(0,count("SELECT COUNT(*) FROM medication_profiles WHERE source_profile_id=?",source));
        assertEquals(1,count("SELECT COUNT(*) FROM care_requests WHERE status='PENDING' AND offered_profile_id=?",source));
    }

    private JsonNode profileRows(User user) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/medication-profiles")
                .header("Authorization", token(user)))
            .andExpect(status().isOk()).andReturn();
        return json.readValue(result.getResponse().getContentAsString(), JsonNode.class);
    }

    private static List<String> idsOf(JsonNode rows) {
        List<String> ids = new java.util.ArrayList<>();
        rows.forEach(row -> ids.add(row.get("id").asText()));
        return ids;
    }

    @Test void relationListShowsOppositePartyForCaregiverAndCaredPerson() throws Exception {
        JsonNode request = createRequest();
        approve(request.get("id").asText(), profileId, true);

        // 照护人视角：关系行要能定位到被照护人的用药档案
        mvc.perform(get("/api/v1/family/relations").header("Authorization", token(liEr)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].myRole").value("CAREGIVER"))
            .andExpect(jsonPath("$[0].profilePersonName").value("李大爷"))
            .andExpect(jsonPath("$[0].profileName").value("李大爷的用药档案"))
            .andExpect(jsonPath("$[0].relationType").value("CHILD"));

        // 被照护人视角：同一行要给的是照护人的姓名、关系与联系方式，而不是自己的档案
        mvc.perform(get("/api/v1/family/relations").header("Authorization", token(liDaYe)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].myRole").value("CARED"))
            .andExpect(jsonPath("$[0].relatedUserName").value("李二"))
            .andExpect(jsonPath("$[0].relatedUserPhoneMasked").value(nullValue()))
            .andExpect(jsonPath("$[0].relationType").value("CHILD"));
    }

    @Test void sameNamesDoNotMerge() throws Exception {
        String offered = dependentProfile(liEr, "李大爷的用药档案", "李大爷");
        JsonNode request = createRequest(Map.of("offeredProfileId",offered,"relationType","CAREGIVER"));
        approveOffered(request.path("id").asText());
        List<String> ids = idsOf(profileRows(liDaYe));
        assertEquals(3,ids.size());
        assertTrue(ids.contains(offered) && ids.contains(profileId));
    }

    @Test void cannotAttachProfileYouDoNotMaintain() throws Exception {
        // 李大爷 自己的档案，李二 只是申请人：不能拿别人的档案当附件
        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "targetUsername", liDaYe.getUsername(), "relationType", "CHILD",
                    "offeredProfileId", profileId))))
            .andExpect(status().isForbidden());

        // 本人档案不能作为代建档案转给其他账号
        String own = profile(liEr);
        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "targetUsername", liDaYe.getUsername(), "relationType", "CHILD",
                    "offeredProfileId", own))))
            .andExpect(status().isForbidden());

        assertEquals(0, count("SELECT COUNT(*) FROM care_requests WHERE requester_id=?", liEr.getId()));
    }

    @Test void requestToUnknownAccountIsRejected() throws Exception {
        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("targetUsername", "no_such_user", "relationType", "CHILD"))))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("targetUsername", liEr.getUsername(), "relationType", "CHILD"))))
            .andExpect(status().isBadRequest());
    }

    /** 手机号账号的用户名是系统生成的，家属只会记得手机号：必须支持按手机号找人 */
    @Test void careRequestCanTargetByPhone() throws Exception {
        String phone = "13800001234";
        jdbc.update("UPDATE users SET phone_hash=?, phone_masked=? WHERE id=?",
            crypto.lookupHash(phone), "138****1234", liDaYe.getId());

        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("targetPhone", phone, "relationType", "CHILD"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.targetName").value("李大爷"))
            .andExpect(jsonPath("$.requestCode").value(org.hamcrest.Matchers.startsWith("CARE-")));

        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("targetPhone", "13900009999", "relationType", "CHILD"))))
            .andExpect(status().isNotFound());
    }

    /* -------------------------------- 工具 -------------------------------- */

    private User user(String displayName) {
        String id = UUID.randomUUID().toString();
        User u = MemberFixture.adult(new User(id, "test_" + id.substring(0, 8), encoder.encode("TestPassword123"), displayName));
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private String profile(User owner) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,profile_type,display_name,person_name,status)
            VALUES(?,?,?,'SELF','李大爷的用药档案','李大爷','ACTIVE')
            """, id, owner.getId(), owner.getId());
        return id;
    }

    /** 家属在自己账号下代写的被照护型档案：owner 为空，主要联系人是他自己 */
    private String dependentProfile(User contact, String displayName, String personName) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,profile_type,
                                            display_name,person_name,dependent_relation,status)
            VALUES(?,NULL,?,'DEPENDENT',?,?,'FATHER','ACTIVE')
            """, id, contact.getId(), displayName, personName);
        return id;
    }

    private String token(User u) { return "Bearer " + jwt.create(u); }

    private Map<String, Object> plan() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("medicineId", medicine);
        p.put("medicineName", "测试药品" + medicine);
        p.put("dosageText", "按已核对资料填写");
        p.put("times", List.of("08:00"));
        p.put("startDate", LocalDate.now().plusDays(1).toString());
        p.put("durationDays", 2);
        p.put("intervalDays", 1);
        p.put("customOtcConfirmed", false);
        p.put("packageSize", 30);
        p.put("packageCount", 1);
        p.put("quantityUnit", "片");
        p.put("expiryDate", LocalDate.now().plusDays(90).toString());
        return p;
    }

    private JsonNode createRequest() throws Exception {
        return createRequest(Map.of());
    }

    private JsonNode createRequest(Map<String, Object> extra) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetUsername", liDaYe.getUsername());
        payload.put("relationType", "CHILD");
        payload.put("note", "爸，我来帮你管理用药");
        payload.putAll(extra);
        return body(mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isOk())
            .andReturn());
    }

    /** 附带档案的审批：不需要选共享哪份，接收原档案 */
    private void approveOffered(String requestId) throws Exception {
        mvc.perform(post("/api/v1/family/care-requests/" + requestId + "/approve")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("allowPlanCreation", true))))
            .andExpect(status().isOk());
    }

    private void approve(String requestId, String targetProfile, boolean allowPlanCreation) throws Exception {
        mvc.perform(post("/api/v1/family/care-requests/" + requestId + "/approve")
                .header("Authorization", token(liDaYe))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "profileId", targetProfile, "allowPlanCreation", allowPlanCreation))))
            .andExpect(status().isOk());
    }

    private JsonNode sendPlan(String targetProfile) throws Exception {
        mvc.perform(post("/api/v1/plan-imports/manual")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("familyMode", true, "text", "虚构原始用药说明"))))
            .andExpect(status().isOk());
        String draftId = jdbc.queryForObject(
            "SELECT id FROM plan_imports WHERE owner_id=? ORDER BY created_at DESC LIMIT 1",
            String.class, liEr.getId());
        return body(mvc.perform(post("/api/v1/plan-imports/" + draftId + "/confirm")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed", true, "targetProfileId", targetProfile,
                    "plans", List.of(plan())))))
            .andExpect(status().isOk())
            .andReturn());
    }

    private String receivePublished(String code) throws Exception {
        return body(mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept")
            .header("Authorization",token(liDaYe)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("profileId",profileId,"confirmed",true))))
            .andExpect(status().isOk()).andReturn()).at("/planIds/0").asText();
    }

    private void grantPublished(String permission,boolean enabled) throws Exception {
        String relation=relationOf(liEr,profileId).path("id").asText();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                "/api/v1/family/relations/"+relation+"/plan-permissions/"+permission)
            .param("enabled",String.valueOf(enabled)).header("Authorization",token(liDaYe)))
            .andExpect(status().isOk());
    }

    private String published() throws Exception {
        approve(createRequest().get("id").asText(),profileId,true);
        return receivePublished(sendPlan(profileId).get("inviteCode").asText());
    }

    private int pendingFor(String id) {
        return count("SELECT COUNT(*) FROM reminder_tasks WHERE status='PENDING' AND plan_id=?",id);
    }

    private JsonNode manage(String id,String action,Map<String,Object> payload,boolean ok) throws Exception {
        var result=mvc.perform(post("/api/v1/reminders/plans/"+id+"/"+action)
            .header("Authorization",token(liEr)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(payload)))
            .andExpect(ok?status().is2xxSuccessful():status().is4xxClientError()).andReturn();
        return body(result);
    }

    private String changeCode(String id) {
        return jdbc.queryForObject("SELECT invite_code FROM plan_invitations WHERE base_plan_id=?",String.class,id);
    }

    @Test void revisionRequiresSeparateGrantAndOnlyChangesFutureAfterAcceptance() throws Exception {
        String id=published();
        var next=plan();
        next.put("times",List.of("10:00","18:00"));
        next.put("doseAmount",2);
        next.put("doseUnit","片");
        var change=Map.<String,Object>of("profileId",profileId,"revision",0,"plan",next);
        manage(id,"revision",change,false);
        grantPublished("EDIT_OWN_REMINDER",true);
        mvc.perform(get("/api/v1/reminders/plan-history/"+id).header("Authorization",token(liEr)))
            .andExpect(jsonPath("$.canManage").value(true)).andExpect(jsonPath("$.canWithdraw").value(false))
            .andExpect(jsonPath("$.canViewRecords").value(true)).andExpect(jsonPath("$.records").exists());
        manage(id,"revision",Map.of("profileId",secondProfileId,"revision",0,"plan",next),false);
        String task=java.util.UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,'COMPLETED')",
            task,id,LocalDate.now().minusDays(1).atTime(8,0));
        jdbc.update("INSERT INTO medication_records(id,actor_id,reminder_task_id,action) VALUES(?,?,?,'TAKEN')",
            java.util.UUID.randomUUID().toString(),liDaYe.getId(),task);
        assertTrue(manage(id,"revision",change,true).get("pending").asBoolean());
        manage(id,"revision",change,false);
        assertEquals(2,pendingFor(id));
        String code=changeCode(id);
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(liDaYe)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.before.times[0]").value("08:00"))
            .andExpect(jsonPath("$.plans[0].times[0]").value("10:00"));
        grantPublished("EDIT_OWN_REMINDER",false);
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"profileId",profileId))))
            .andExpect(status().is4xxClientError());
        assertEquals(2,pendingFor(id));
        grantPublished("EDIT_OWN_REMINDER",true);
        assertEquals(id,receivePublished(code));
        assertEquals(id,receivePublished(code));
        assertEquals(4,pendingFor(id));
        manage(id,"revision",change,false);
        manage(id,"pause",Map.of(),true);
        assertEquals(0,pendingFor(id));
        manage(id,"resume",Map.of(),true);
        assertEquals(4,pendingFor(id));
        grantPublished("DELETE_OWN_REMINDER",true);
        manage(id,"stop",Map.of("profileId",profileId,"revision",1),true);
        assertEquals(0,pendingFor(id));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_records WHERE action='TAKEN' AND reminder_task_id=?",task));
        mvc.perform(get("/api/v1/reminders/plan-history/"+id).header("Authorization",token(liDaYe)))
            .andExpect(jsonPath("$.historyStatus").value("STOPPED"));
    }

    private String publishAnother(String replace) throws Exception {
        String draft=body(mvc.perform(post("/api/v1/plan-imports/manual")
            .header("Authorization",token(liEr)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("familyMode",true,"text","补充资料"))))
            .andExpect(status().isOk()).andReturn()).get("id").asText();
        var p=plan();
        var payload=new LinkedHashMap<String,Object>();
        if (replace!=null) {
            payload.put("replacesPlanId",replace);
            payload.put("replacesRevision",0);
        } else p.put("startDate",LocalDate.now().plusDays(10).toString());
        payload.put("plans",List.of(p));
        payload.put("confirmed",true);
        payload.put("targetProfileId",profileId);
        return body(mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm")
            .header("Authorization",token(liEr)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(payload))).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
    }

    @Test void supplementReplacementAndWithdrawalAreScopedToReceiverAndPlan() throws Exception {
        String original=published();
        String other=receivePublished(publishAnother(null));
        grantPublished("EDIT_OWN_REMINDER",true);
        String code=publishAnother(original);
        assertEquals(2,pendingFor(original));
        String replacement=receivePublished(code);
        assertEquals(replacement,receivePublished(code));
        assertEquals(0,pendingFor(original));
        assertEquals(2,pendingFor(replacement));
        var payload=Map.<String,Object>of("profileId",profileId,"recipientId",liDaYe.getId(),"revision",0);
        manage(replacement,"withdraw",payload,false);
        grantPublished("DELETE_OWN_REMINDER",true);
        manage(replacement,"withdraw",Map.of("profileId",profileId,"recipientId",liEr.getId(),"revision",0),false);
        assertEquals(2,pendingFor(replacement));
        manage(replacement,"withdraw",payload,true);
        manage(replacement,"withdraw",payload,false);
        assertEquals(0,pendingFor(replacement));
        assertEquals(2,pendingFor(other));
        assertEquals(1,count("SELECT COUNT(*) FROM user_notifications WHERE title='用药计划已撤回' AND user_id=?",liDaYe.getId()));
        assertEquals("ACTIVE",relationOf(liEr,profileId).get("status").asText());
        mvc.perform(get("/api/v1/reminders/plan-history/"+replacement).header("Authorization",token(liDaYe)))
            .andExpect(jsonPath("$.historyStatus").value("WITHDRAWN"));
    }

    @Test void pausedRevisionRejectAndMedicineSwitchDoNotReenableReminders() throws Exception {
        String id=published();
        grantPublished("EDIT_OWN_REMINDER",true);
        var next=plan();
        next.put("times",List.of("09:00"));
        manage(id,"revision",Map.of("profileId",profileId,"revision",0,"plan",next),true);
        String code=changeCode(id);
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/reject").header("Authorization",token(liDaYe)))
            .andExpect(status().is2xxSuccessful());
        assertEquals(2,pendingFor(id));
        next.remove("medicineId");
        next.put("medicineName","新测试药品");
        next.put("customOtcConfirmed",true);
        manage(id,"revision",Map.of("profileId",profileId,"revision",0,"plan",next),true);
        assertEquals(2,pendingFor(id));
        String medicineCode=jdbc.queryForObject("SELECT invite_code FROM plan_invitations WHERE base_plan_id=? AND closed_status IS NULL",String.class,id);
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/pause").param("profileId",secondProfileId)
            .header("Authorization",token(liEr))).andExpect(status().is4xxClientError());
        assertEquals(2,pendingFor(id));
        manage(id,"pause",Map.of(),true);
        String changed=receivePublished(medicineCode);
        assertEquals(0,pendingFor(changed));
        assertEquals(0,pendingFor(id));
        assertEquals(id,jdbc.queryForObject("SELECT previous_plan_id FROM plan_origins WHERE plan_id=?",String.class,changed));
        assertEquals(1,count("SELECT COUNT(*) FROM plan_stock_boxes WHERE plan_id=?",id));
        mvc.perform(get("/api/v1/reminders/plan-history/"+changed).header("Authorization",token(liDaYe)))
            .andExpect(jsonPath("$.historyStatus").value("PAUSED"));
        manage(changed,"resume",Map.of(),true);
        assertEquals(2,pendingFor(changed));
        assertEquals(0,pendingFor(id));
    }

    @Test void failedReplacementRollsBackOriginalPlanAndTasks() throws Exception {
        String id=published();
        grantPublished("EDIT_OWN_REMINDER",true);
        String code=publishAnother(id);
        String other=receivePublished(publishAnother(null));
        jdbc.update("UPDATE medication_plans SET start_date=?, end_date=? WHERE id=?",
            LocalDate.now().plusDays(1),LocalDate.now().plusDays(2),other);
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"profileId",profileId))))
            .andExpect(status().isConflict());
        assertEquals(2,pendingFor(id));
        assertEquals(2,pendingFor(other));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE status='ACTIVE' AND id=?",id));
        assertEquals(1,count("SELECT COUNT(*) FROM plan_invitations WHERE accepted_by IS NULL AND invite_code=?",code));
    }

    @Test void receivedProfilePlanKeepsSenderAndRequiresAcceptanceForOwnerEdits() throws Exception {
        String source=sourceWithReminders();
        String id=jdbc.queryForObject("SELECT id FROM medication_plans WHERE profile_id=?",String.class,source);
        String selected=choice(source);
        var req=createRequest(Map.of("offeredProfileId",source,"relationType","RELATIVE",
            "startReminder",true,"planTokens",List.of(selected)));
        acceptPlans(req,selected,200);
        assertEquals(liEr.getId(),jdbc.queryForObject("SELECT shared_by FROM medication_plans WHERE id=?",String.class,id));
        var next=plan();
        next.put("dosageText","测试用法");
        next.put("startDate",LocalDate.now().minusDays(2).toString());
        next.put("durationDays",6);
        next.put("intervalDays",2);
        var change=Map.<String,Object>of("profileId",source,"revision",0,"plan",next);
        // 照护关系存续期间，被照护人默认不能自行修改服药周期/时间
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/revision").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(change)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        // 由该档案的照护人逐项开放「服药时间与周期」后，被照护人可以改这一项（其他项不自动开放）
        String relationId = relationOf(liEr, source).path("id").asText();
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(liEr)))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/revision").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(change)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(true));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE plan_revision=0 AND id=?",id));
        mvc.perform(post("/api/v1/plan-invitations/"+changeCode(id)+"/accept").header("Authorization",token(liDaYe))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"profileId",source))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.planIds[0]").value(id));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_plans WHERE plan_revision=1 AND id=?",id));
    }

    /* ---------------------- 照护权限接口与自修改例外 · 被照护人执行期不可申请照护他人 ---------------------- */

    /**
     * 小程序仅在照护人账号展示“允许被照护人自行修改”开关，被照护人账号不展示功能授权开关。
     * 后端仍保留并校验档案本人逐项授权照护人的接口：照护人不能自行扩权，只能主动放弃已有权限；
     * 自修改例外只能由照护人设置，无关第三人不能修改。
     */
    @Test void caregiverCannotSelfGrantAndOnlyOwnerCanTogglePermissions() throws Exception {
        JsonNode request = createRequest();
        approve(request.get("id").asText(), profileId, true);
        String relationId = relationOf(liEr, profileId).path("id").asText();

        // 照护人不能自己给自己开门：开启任何权限都 403
        for (String code : List.of("CONFIRM_MEDICATION", "EDIT_OWN_REMINDER", "DELETE_OWN_REMINDER",
            "EDIT_PLAN_SCHEDULE", "EDIT_PLAN_MEDICINE", "MANAGE_REMINDER_SETTINGS")) {
            mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/" + code)
                    .param("enabled", "true").header("Authorization", token(liEr)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SELF_GRANT_FORBIDDEN"));
        }

        // 被照护人（档案本人）逐项授权照护人：每一项独立、由本人授予
        for (String code : List.of("CONFIRM_MEDICATION", "EDIT_PLAN_SCHEDULE", "DELETE_OWN_REMINDER")) {
            JsonNode toggledOn = body(mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/" + code)
                    .param("enabled", "true").header("Authorization", token(liDaYe)))
                .andExpect(status().isOk()).andReturn());
            assertEquals(relationId, toggledOn.path("id").asText());
            assertTrue(toggledOn.path("authorizations").toString().contains(code),
                "档案本人打开 " + code + " 后应出现在照护人授权列表");
            if (List.of("CONFIRM_MEDICATION", "DELETE_OWN_REMINDER").contains(code)) {
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM care_authorizations WHERE family_relation_id=?"
                    + " AND permission_code=? AND granted_by=? AND revoked_at IS NULL",
                    Integer.class, relationId, code, liDaYe.getId()),
                    "授权应由档案本人授出");
            }
        }
        // 新结构化权限写入 care_permission_grants，按项独立
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM care_permission_grants WHERE family_relation_id=?"
            + " AND grantee_user_id=? AND permission_code='EDIT_PLAN_SCHEDULE' AND granted_by=? AND revoked_at IS NULL",
            Integer.class, relationId, liEr.getId(), liDaYe.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM care_permission_grants WHERE family_relation_id=?"
            + " AND grantee_user_id=? AND permission_code='EDIT_PLAN_MEDICINE' AND revoked_at IS NULL",
            Integer.class, relationId, liEr.getId()));

        // 照护人可以主动放弃自己已有的权限（关闭成功）
        JsonNode toggledOff = body(mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "false").header("Authorization", token(liEr)))
            .andExpect(status().isOk()).andReturn());
        assertTrue(!toggledOff.path("authorizations").toString().contains("EDIT_PLAN_SCHEDULE"),
            "照护人主动放弃后应被撤销");

        // 无关的第三人不能替别人改开关
        User stranger = user("路人甲");
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/CONFIRM_MEDICATION")
                .param("enabled", "false").header("Authorization", token(stranger)))
            .andExpect(status().isForbidden());
        // 照护人不能给被照护人设置自修改例外；只有照护人能设置
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(liDaYe)))
            .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(liEr)))
            .andExpect(status().isOk());
    }

    @Test void adultWithActivePlanCanStillApplyToCareForAnotherProfile() throws Exception {
        JsonNode request = createRequest();
        approve(request.get("id").asText(), profileId, true);
        String relation = relationOf(liEr,profileId).path("id").asText();
        insertPlan(profileId, LocalDate.now(), LocalDate.now().plusDays(3));
        mvc.perform(get("/api/v1/family/care-requests/eligibility").header("Authorization", token(liDaYe)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true));
        assertEquals(relation,relationOf(liEr,profileId).path("id").asText());
    }

    /** 照护人自己不是被照护对象：即使名下有执行中的计划，也不受该规则限制 */
    @Test void caregiverWithOwnActivePlanCanStillApply() throws Exception {
        String own = profile(liEr);
        insertPlan(own, LocalDate.now(), LocalDate.now().plusDays(2));
        mvc.perform(get("/api/v1/family/care-requests/eligibility").header("Authorization", token(liEr)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true));
        mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(liEr))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("targetUsername", liDaYe.getUsername(), "relationType", "CHILD"))))
            .andExpect(status().isOk());
    }

    private String insertPlan(String targetProfile, LocalDate start, LocalDate end) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,created_by,profile_id,medicine_id,start_date,end_date,
                                         status,care_pending,reminder_enabled,created_at)
            VALUES(?,?,?,?,?,?,'ACTIVE',0,1,CURRENT_TIMESTAMP)
            """, id, liEr.getId(), targetProfile, medicine, start, end);
        return id;
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private int count(String sql, Object arg) {
        Integer value = arg == null ? jdbc.queryForObject(sql, Integer.class)
            : jdbc.queryForObject(sql, Integer.class, arg);
        return value == null ? 0 : value;
    }
}
