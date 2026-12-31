package com.example.medremind;

import com.example.medremind.ai.PlanExtractionClient;
import com.example.medremind.domain.*;
import com.example.medremind.repository.*;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.PlatformTransactionManager;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:planworkflow;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class PlanWorkflowTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired NotificationService notifications;
    @Autowired CryptoService crypto;
    @Autowired com.example.medremind.ai.AiAuthorizedContextRepository aiContexts;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean PlanExtractionClient extraction;
    @MockitoBean SmsGateway sms;
    User a,b;
    String profile,otherProfile,medicine;
    @Autowired com.example.medremind.service.ReminderDispatch dispatch;
    @Autowired com.example.medremind.service.ReminderPreferenceService prefs;
    @BeforeEach void prepare() {
        for(String role:List.of("USER","ADMIN")) if(!roles.existsById(role))roles.save(new Role(role,role));
        a=user("USER");b=user("USER");
        profile=profile(a);otherProfile=profile(b);
        String category=UUID.randomUUID().toString();medicine=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)",category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?, ?,1,'PUBLISHED',?)",medicine,"测试药品"+medicine,"测试药品"+medicine,category,a.getId());
    }
    private User user(String role) {
        String id=UUID.randomUUID().toString();User u=MemberFixture.adult(new User(id,"test_"+id.substring(0,8),encoder.encode("TestPassword123"),"虚构测试用户"));u.addRole(roles.findById(role).orElseThrow());return users.saveAndFlush(u);
    }
    private String profile(User user) {
        String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,profile_type,display_name,status) VALUES(?,?,?,'SELF','虚构用药档案','ACTIVE')",id,user.getId(),user.getId());return id;
    }
    private String token(User u) {return "Bearer "+jwt.create(u);}
    private Map<String,Object> plan() {
        Map<String,Object> plan = new LinkedHashMap<>(Map.of("medicineId",medicine,"medicineName","测试药品"+medicine,"dosageText","按已核对资料填写","times",List.of("08:00"),"startDate",LocalDate.now().plusDays(1).toString(),"durationDays",2,"intervalDays",1,"customOtcConfirmed",false));
        plan.put("packageSize", 30);
        plan.put("packageCount", 1);
        plan.put("quantityUnit", "片");
        plan.put("expiryDate", LocalDate.now().plusDays(200).toString());
        return plan;
    }
    private JsonNode body(MvcResult result)throws Exception{return json.readTree(result.getResponse().getContentAsString());}
    private String manual(User u)throws Exception {
        var request=new LinkedHashMap<String,Object>();request.put("profileId",profile);request.put("text","虚构原始用药说明");
        return body(mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(u)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isOk()).andReturn()).get("id").asText();
    }
    private ResultActions confirm(User u,String id)throws Exception {
        return mvc.perform(post("/api/v1/plan-imports/"+id+"/confirm").header("Authorization",token(u)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(plan())))));
    }
    private String createPlan()throws Exception{return body(confirm(a,manual(a)).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();}
    @Test void soleCaregiverReceivesDependentScheduleAndCalendar() throws Exception {
        String dependent = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,primary_contact_user_id,profile_type,display_name,status)
            VALUES (?,?,'DEPENDENT','照护档案','ACTIVE')
            """, dependent, a.getId());
        // 与小程序「保存到档案」相同，先在代管档案下预检，再创建并确认草稿。
        String check = json.writeValueAsString(Map.of("profileId", dependent, "plans", List.of(plan())));
        mvc.perform(post("/api/v1/reminders/plan-conflicts/check").header("Authorization", token(b))
                .contentType(MediaType.APPLICATION_JSON).content(check))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));
        mvc.perform(post("/api/v1/reminders/plan-conflicts/check").header("Authorization", token(a))
                .contentType(MediaType.APPLICATION_JSON).content(check))
            .andExpect(status().isOk()).andExpect(jsonPath("$.conflicts").isEmpty());
        String draft = body(mvc.perform(post("/api/v1/plan-imports/manual")
                .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", dependent, "familyMode", true, "text", "测试资料"))))
            .andExpect(status().isOk()).andReturn()).get("id").asText();
        var payload = new LinkedHashMap<String,Object>(Map.of("confirmed", true, "plans", List.of(plan()),
            "targetProfileId", profile, "startReminder", false));
        mvc.perform(post("/api/v1/plan-imports/{id}/confirm", draft).header("Authorization", token(a))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
            .andExpect(status().isBadRequest());
        payload.put("targetProfileId", dependent);
        String planId = body(mvc.perform(post("/api/v1/plan-imports/{id}/confirm", draft)
                .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload))).andExpect(status().isOk()).andReturn())
            .get("planIds").get(0).asText();
        String path = "/api/v1/reminders/plans/" + planId;
        mvc.perform(put(path).header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"times\":[\"09:30\"]}")).andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?", Integer.class, planId));
        mvc.perform(post(path + "/enable").header("Authorization", token(b))).andExpect(status().isNotFound());
        mvc.perform(post(path + "/enable").header("Authorization", token(a))).andExpect(status().isOk());
        jdbc.update("UPDATE reminder_tasks SET scheduled_at=? WHERE plan_id=?",
            java.sql.Timestamp.valueOf(LocalDateTime.now().minusSeconds(15)), planId);
        new ReminderDeliveryScheduler(jdbc, notifications, sms, crypto, transactions, dispatch, prefs, true).deliverDue();
        assertEquals(2, jdbc.queryForObject("""
            SELECT COUNT(*) FROM reminder_deliveries d JOIN reminder_tasks t ON t.id=d.task_id
            WHERE t.plan_id=? AND d.channel='IN_APP' AND d.user_id=?
            """, Integer.class, planId,a.getId()));
        mvc.perform(post(path + "/pause").header("Authorization", token(a))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/reminder-channels/calendar").param("profileId", dependent)
            .header("Authorization", token(a))).andExpect(status().isOk());
        assertEquals(dependent, jdbc.queryForObject("SELECT profile_id FROM medication_plans WHERE id=?", String.class, planId));
    }
    @Test void manualConfirmationCreatesRealTasksOnceAndKeepsOrigin()throws Exception {
        String draft=manual(a);
        String first=body(confirm(a,draft).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        String second=body(confirm(a,draft).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        assertEquals(first,second);assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?",Integer.class,first));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM plan_invitations WHERE provider_user_id=?",Integer.class,a.getId()));
        mvc.perform(get("/api/v1/plans/"+first+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.originalText").value("虚构原始用药说明"));
        mvc.perform(get("/api/v1/plans/"+first+"/origin").header("Authorization",token(b))).andExpect(status().isNotFound());
        confirm(b,draft).andExpect(status().isNotFound());
    }
    /**
     * 核对草稿时补填的库存与有效期必须落到计划上：
     * 录入助手的表单与「新建用药提醒」共用同一组字段，如果这里只存剂量文本，
     * 统计页就永远算不出剩余量与到期预警。
     */
    @Test void confirmedDraftCarriesStockAndExpiry()throws Exception {
        Map<String,Object> p=new LinkedHashMap<>();
        p.put("medicineId",medicine);
        p.put("medicineName","测试药品"+medicine);
        p.put("dosageText","每次 1 片");
        p.put("times",List.of("08:00","20:00"));
        p.put("startDate",LocalDate.now().plusDays(1).toString());
        p.put("durationDays",3);
        p.put("intervalDays",1);
        p.put("customOtcConfirmed",false);
        p.put("doseAmount",1.5);
        p.put("doseUnit","片");
        p.put("totalQuantity",99); // 后端必须忽略提交的合计
        p.put("packageSize",15);
        p.put("packageCount",2);
        p.put("quantityUnit","片");
        p.put("expiryDate",LocalDate.now().plusDays(200).toString());

        String draft=manual(a);
        var result=mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(a))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(p)))))
            .andExpect(status().isOk()).andReturn();
        String planId=body(result).get("planIds").get(0).asText();

        var row=jdbc.queryForMap("SELECT dose_amount,dose_unit,total_quantity,remaining_quantity,quantity_unit,expiry_date FROM medication_plans WHERE id=?",planId);
        assertEquals(0,new java.math.BigDecimal("1.5").compareTo((java.math.BigDecimal)row.get("dose_amount")));
        assertEquals("片",row.get("dose_unit"));
        assertEquals(0,new java.math.BigDecimal("30").compareTo((java.math.BigDecimal)row.get("total_quantity")));
        assertEquals(0,new java.math.BigDecimal("30").compareTo((java.math.BigDecimal)row.get("remaining_quantity")));
        assertEquals("片",row.get("quantity_unit"));
        assertEquals(java.sql.Date.valueOf(LocalDate.now().plusDays(200)),row.get("expiry_date"));
    }

    @Test void incompleteInventoryCanBeSavedButCannotBeConfirmed() throws Exception {
        String draft = manual(a);
        var partial = new LinkedHashMap<>(plan());
        partial.remove("packageCount");
        partial.remove("expiryDate");
        mvc.perform(put("/api/v1/plan-imports/" + draft).header("Authorization", token(a))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("plans", List.of(partial)))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.candidates[0].packageSize").value(30));
        mvc.perform(post("/api/v1/plan-imports/" + draft + "/confirm").header("Authorization", token(a))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("confirmed", true, "plans", List.of(partial)))))
            .andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?", Integer.class, profile));
    }

    @Test void actualIntakeMatchesUnitsAndCorrectionAndUndoAreIdempotent() throws Exception {
        String plan = createPlan();
        jdbc.update("UPDATE medication_plans SET dose_amount=2,dose_unit='片' WHERE id=?", plan);
        mvc.perform(get("/api/v1/reminders/plan-history/"+plan).header("Authorization",token(a)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.canManage").value(true))
            .andExpect(jsonPath("$.medicineId").value(medicine)).andExpect(jsonPath("$.profileId").value(profile));
        String url = "/api/v1/reminders/plans/"+plan+"/inventory?profileId="+profile+"&medicineId="+medicine;
        JsonNode inventory = body(mvc.perform(get(url).header("Authorization",token(a)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.boxes[0].quantity").value(30)).andReturn());
        String box = inventory.get("boxes").get(0).get("id").asText();
        var payload = Map.of("revision",0,"threshold",5,"unit","片","boxes",List.of(Map.of(
            "id",box,"quantity","6","unit","片","expiryDate",LocalDate.now().plusDays(200).toString())));
        mvc.perform(put(url).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(payload))).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        mvc.perform(put(url).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(payload))).andExpect(status().isConflict());
        String task = jdbc.queryForObject("SELECT id FROM reminder_tasks WHERE plan_id=? ORDER BY scheduled_at LIMIT 1",
            String.class, plan);
        jdbc.update("UPDATE reminder_tasks SET scheduled_at=? WHERE id=?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)), task);
        String endpoint = "/api/v1/reminders/" + task;
        String mismatch = "{\"action\":\"TAKEN\",\"actualQuantity\":2,\"actualUnit\":\"毫升\"}";
        mvc.perform(post(endpoint + "/actions").header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(mismatch)).andExpect(status().isOk());
        assertBalance(plan, "6");
        mvc.perform(post(endpoint + "/actions").header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(mismatch)).andExpect(status().isConflict());
        String correction = "{\"actualQuantity\":2,\"actualUnit\":\"片\"}";
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(endpoint + "/intake").header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content(correction)).andExpect(status().isOk());
            assertBalance(plan, "4");
        }
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(endpoint + "/intake").header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"undo\":true}")).andExpect(status().isOk());
            assertBalance(plan, "6");
        }
        mvc.perform(post(endpoint + "/actions").header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"action\":\"TAKEN\",\"actualQuantity\":1,\"actualUnit\":\"片\"}")).andExpect(status().isOk());
        assertBalance(plan, "5");
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='LOW_STOCK' AND user_id=?",
            Integer.class, a.getId()));
    }

    private void assertBalance(String plan, String expected) {
        BigDecimal actual = jdbc.queryForObject("SELECT remaining_quantity FROM medication_plans WHERE id=?", BigDecimal.class, plan);
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    @Test void selfPurposeCannotUseManagedDependentProfileEvenWithPermission()throws Exception {
        String source=manual(a);
        jdbc.update("UPDATE medication_profiles SET owner_user_id=NULL,profile_type='DEPENDENT' WHERE id=?",profile);
        // Primary contact retains permission, but it is not the account holder's own medication plan.
        confirm(a,source).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("profileId",profile,"text","test")))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","LONG_TEXT").param("text","test").param("consent","true").header("Authorization",token(a))).andExpect(status().isBadRequest());
        verifyNoInteractions(extraction);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
    }
    @Test void historicalPlansKeepSnapshotsRecordsAndDoNotRestoreReminders()throws Exception {
        String ended=createPlan();jdbc.update("UPDATE medication_plans SET start_date=?,end_date=? WHERE id=?",java.sql.Date.valueOf(LocalDate.now().minusDays(4)),java.sql.Date.valueOf(LocalDate.now().minusDays(1)),ended);
        String stopped=createPlan();jdbc.update("UPDATE medication_plans SET status='STOPPED' WHERE id=?",stopped);
        String deleted=createPlan();jdbc.update("UPDATE medication_plans SET status='STOPPED',deleted_at=CURRENT_TIMESTAMP WHERE id=?",deleted);
        createPlan();
        String task=jdbc.queryForList("SELECT id FROM reminder_tasks WHERE plan_id=?",String.class,ended).get(0);
        jdbc.update("INSERT INTO medication_records(id,actor_id,reminder_task_id,action,note,actual_at) VALUES(?,?,?,'TAKEN','历史服药测试记录',CURRENT_TIMESTAMP)",UUID.randomUUID().toString(),a.getId(),task);
        int before=jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=?",Integer.class,profile);
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
        for(String state:List.of("ENDED","STOPPED","DELETED"))mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).param("status",state).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/reminders/plan-history/"+ended).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.historyStatus").value("ENDED")).andExpect(jsonPath("$.times[0]").value("08:00")).andExpect(jsonPath("$.records.total").value(1)).andExpect(jsonPath("$.records.items[0].action").value("TAKEN"));
        mvc.perform(get("/api/v1/plans/"+deleted+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.originalText").value("虚构原始用药说明"));
        var basic=aiContexts.loadHistorical(a,profile,"过往计划");
        assertFalse(basic.digest().contains("虚构原始用药说明"));
        assertFalse(basic.digest().contains("操作留痕节选"));
        var context=aiContexts.loadHistorical(a,profile,"请查询过往计划，计划编号："+ended);
        assertTrue(context.hasData());assertEquals(1,context.citations().size());assertEquals(ended,context.citations().get(0).sourceRefId());assertTrue(context.digest().contains("已结束"));assertTrue(context.digest().contains("TAKEN"));assertTrue(context.digest().contains("虚构原始用药说明"));
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=?",Integer.class,profile));
    }
    @Test void historicalPlanAccessAndAiRetrievalRespectSeparateRecordPermissions()throws Exception {
        String id=createPlan();jdbc.update("UPDATE medication_plans SET status='STOPPED' WHERE id=?",id);
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/reminders/plan-history/"+id).header("Authorization",token(b))).andExpect(status().isNotFound());
        var denied=aiContexts.loadHistorical(b,profile,"过往计划");assertFalse(denied.hasData());assertTrue(denied.citations().isEmpty());
        String relation=UUID.randomUUID().toString();jdbc.update("INSERT INTO family_relations(id,profile_id,related_user_id,status) VALUES(?,?,?,'ACTIVE')",relation,profile,b.getId());
        for(String permission:List.of("VIEW_PROFILE","VIEW_REMINDERS"))jdbc.update("INSERT INTO care_authorizations(id,family_relation_id,permission_code,granted_by) VALUES(?,?,?,?)",UUID.randomUUID().toString(),relation,permission,a.getId());
        mvc.perform(get("/api/v1/reminders/plan-history/"+id).header("Authorization",token(b))).andExpect(status().isOk()).andExpect(jsonPath("$.canViewRecords").value(false)).andExpect(jsonPath("$.records").doesNotExist());
        var allowed=aiContexts.loadHistorical(b,profile,"过往计划");assertTrue(allowed.hasData());assertTrue(allowed.digest().contains("无服药记录查看权限"));assertFalse(allowed.digest().contains("服药记录总数"));
        jdbc.update("UPDATE care_authorizations SET revoked_at=CURRENT_TIMESTAMP WHERE family_relation_id=?",relation);
        assertFalse(aiContexts.loadHistorical(b,profile,"过往计划").hasData());
        mvc.perform(get("/api/v1/reminders/plan-history/"+id).header("Authorization",token(b))).andExpect(status().isNotFound());
    }
    @Test void historicalSearchAndEmptyResultsAreExplicit()throws Exception {
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        assertEquals("NO_HISTORY",aiContexts.loadHistorical(a,profile,"过往用药计划").reason());
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).param("page","0").header("Authorization",token(a))).andExpect(status().isBadRequest());
        String id=createPlan();jdbc.update("UPDATE medication_plans SET status='STOPPED' WHERE id=?",id);
        mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).param("keyword","没有这款药").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }
    @Test void recognitionOnlyCreatesDraftAndImagesArePrivate()throws Exception {
        when(extraction.extract(anyString(),any(),anyString())).thenReturn(new PlanExtractionClient.Extraction("虚构药袋原文",json.valueToTree(List.of(Map.of("medicineName","测试药品","times",List.of()))),"mock-vision"));
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l9sAAAAASUVORK5CYII=");
        var result=mvc.perform(multipart("/api/v1/plan-imports/extract").file(new MockMultipartFile("file","medicine.png","image/png",png)).param("profileId",profile).param("sourceType","DRUG_PACKAGE").param("consent","true").header("Authorization",token(a))).andExpect(status().isOk()).andReturn();
        String id=body(result).get("id").asText();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
        mvc.perform(get("/api/v1/plan-sources/"+id+"/image").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(content().bytes(png));
        mvc.perform(get("/api/v1/plan-sources/"+id+"/image").header("Authorization",token(b))).andExpect(status().isNotFound());
    }
    @Test void voiceTextIsAnOwnedDraftAndNeverAutomaticallyCreatesAPlan()throws Exception {
        when(extraction.extract(anyString(),isNull(),isNull())).thenReturn(new PlanExtractionClient.Extraction("虚构语音转写原文",json.valueToTree(List.of(Map.of("medicineName","测试药品"))),"mock-text"));
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","VOICE").param("text","虚构语音转写原文").header("Authorization",token(a))).andExpect(status().isBadRequest());
        verifyNoInteractions(extraction);
        var result=mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","VOICE").param("text","虚构语音转写原文").param("consent","true").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.sourceType").value("VOICE")).andReturn();
        String id=body(result).get("id").asText();
        assertEquals(a.getId(),jdbc.queryForObject("SELECT owner_id FROM plan_imports WHERE id=?",String.class,id));
        assertEquals("虚构语音转写原文",crypto.decrypt(jdbc.queryForObject("SELECT original_text FROM plan_imports WHERE id=?",String.class,id)));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
        confirm(b,id).andExpect(status().isNotFound());
    }
    @Test void noConsentNoPermissionAndInvalidImageNeverCallModel()throws Exception {
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","LONG_TEXT").param("text","虚构文字").header("Authorization",token(a))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","LONG_TEXT").param("consent","true").param("text","虚构文字").header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(multipart("/api/v1/plan-imports/extract").file(new MockMultipartFile("file","bad.png","image/png","not-an-image".getBytes())).param("profileId",profile).param("sourceType","PAPER").param("consent","true").header("Authorization",token(a))).andExpect(status().isBadRequest());
        verifyNoInteractions(extraction);
    }
    private String familyDraft()throws Exception {
        return body(mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(b)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"familyMode\":true,\"text\":\"已核对的药品说明\"}")).andExpect(status().isOk()).andReturn()).get("id").asText();
    }
    /** 建立 b 照护 a 的关系，并授予「代为建立用药计划」；这是代录计划的唯一入口。 */
    private void authorizePlanShare() {
        String relationId=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_relations(id,profile_id,related_user_id,relation_type,status,confirmed_by,confirmed_at)
            VALUES(?,?,?,'CHILD','ACTIVE',?,CURRENT_TIMESTAMP)
            """,relationId,profile,b.getId(),a.getId());
        for(String permission:List.of("VIEW_PROFILE","VIEW_REMINDERS","ADD_OTC_REMINDER"))
            jdbc.update("""
                INSERT INTO care_authorizations(id,family_relation_id,permission_code,granted_by,granted_at)
                VALUES(?,?,?,?,CURRENT_TIMESTAMP)
                """,UUID.randomUUID().toString(),relationId,permission,a.getId());
    }
    private ResultActions shareFamilyPlan(String draft,boolean startReminder)throws Exception {
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("confirmed",true);
        request.put("targetProfileId",profile);
        request.put("plans",List.of(plan()));
        request.put("startReminder",startReminder);
        return mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(b))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)));
    }
    private String familyShare()throws Exception {
        authorizePlanShare();
        return body(shareFamilyPlan(familyDraft(),true).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
    }
    @Test void familyShareTransfersCompletePlanOnceWithoutGrantingPrivateAccess()throws Exception {
        String code=familyShare();
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE created_by=?",Integer.class,b.getId()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=?",Integer.class,otherProfile));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.codeType").value("FAMILY_OTC"));
        String path="/api/v1/plan-invitations/"+code+"/accept",payload=json.writeValueAsString(Map.of("profileId",profile,"confirmed",true));
        String id=body(mvc.perform(post(path).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        mvc.perform(post(path).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk()).andExpect(jsonPath("$.planIds[0]").value(id));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?",Integer.class,id));
        assertEquals("GUARDIAN_OTC",jdbc.queryForObject("SELECT source_type FROM medication_plans WHERE id=?",String.class,id));
        assertEquals(a.getId(),jdbc.queryForObject("SELECT created_by FROM medication_plans WHERE id=?",String.class,id));
        assertEquals(b.getId(),jdbc.queryForObject("SELECT provided_by FROM plan_origins WHERE plan_id=?",String.class,id));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE created_by=?",Integer.class,b.getId()));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id WHERE p.profile_id=?",Integer.class,otherProfile));
        mvc.perform(get("/api/v1/plans/"+id+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.note").value("计划内容由录入者核对确认；模型识别结果不等同于医生医嘱"));
        // 照护人 b 有档案查看权，但与此无关的第三个账号仍不能读到计划来源
        mvc.perform(get("/api/v1/plans/"+id+"/origin").header("Authorization",token(user("USER")))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/plan-codes").header("Authorization",token(b))).andExpect(status().isOk()).andExpect(jsonPath("$[0].inviteCode").value(code)).andExpect(jsonPath("$[0].acceptedPlans").doesNotExist()).andExpect(jsonPath("$[0].plans[0].medicineName").value("测试药品"+medicine));
        mvc.perform(get("/api/v1/plan-codes").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void familyPlanCanBeSentWithoutEnablingReminders()throws Exception {
        authorizePlanShare();
        String draft=familyDraft();
        String code=body(shareFamilyPlan(draft,false).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();

        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.startReminder").value(false));

        String planId=body(mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(a))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId",profile,"confirmed",true))))
            .andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();

        // 接收只落计划，不生成剂次；提醒开关为关闭，可在计划列表里再开启
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?",Integer.class,planId));
        assertEquals(0,jdbc.queryForObject("SELECT reminder_enabled FROM medication_plans WHERE id=?",Integer.class,planId));
    }

    @Test void familyShareRemainsBoundToRecipientAfterUsernameChange()throws Exception {
        String code=familyShare(),old=a.getUsername();
        jdbc.update("UPDATE users SET username=? WHERE id=?","renamed_"+UUID.randomUUID().toString().substring(0,8),a.getId());
        jdbc.update("UPDATE users SET username=? WHERE id=?",old,b.getId());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(b))).andExpect(status().isNotFound());
    }
    @Test void familyPlanRequiresCareAuthorizationAndRejectsOwnProfile()throws Exception {
        String draft=familyDraft();
        // 没有照护关系时，光知道档案 id 也发不出去
        shareFamilyPlan(draft,true).andExpect(status().isNotFound());
        // 缺少接收档案时明确拒绝，不再退回"输入用户名 + 计划码"
        mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(b))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(plan())))))
            .andExpect(status().isBadRequest());
        // 授权后可以正常发送
        authorizePlanShare();
        shareFamilyPlan(draft,true).andExpect(status().isOk());
        // 自己的档案不能被当作"被照护人档案"
        mvc.perform(post("/api/v1/plan-imports/"+familyDraft()+"/confirm").header("Authorization",token(b))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirmed",true,"targetProfileId",otherProfile,"plans",List.of(plan())))))
            .andExpect(status().isBadRequest());
    }
    @Test void familyShareRechecksMedicineCategoryAtGenerationAndAcceptance()throws Exception {
        authorizePlanShare();
        String category=jdbc.queryForObject("SELECT category_id FROM medicines WHERE id=?",String.class,medicine);
        jdbc.update("UPDATE medicine_categories SET category_type='RX' WHERE id=?",category);
        shareFamilyPlan(familyDraft(),true).andExpect(status().isBadRequest());
        jdbc.update("UPDATE medicine_categories SET category_type='OTC' WHERE id=?",category);
        String code=familyShare();
        jdbc.update("UPDATE medicine_categories SET category_type='RX' WHERE id=?",category);
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",profile,"confirmed",true)))).andExpect(status().isBadRequest());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
    }
    @Test void prescriptionMedicineCanBeImportedThroughUserDraft()throws Exception {
        jdbc.update("UPDATE medicine_categories SET category_type='PRESCRIPTION' WHERE id=(SELECT category_id FROM medicines WHERE id=?)",medicine);
        confirm(a,manual(a)).andExpect(status().isOk());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
    }
    @Test void calendarContainsStableUidsAndAlarmAndChecksPermission()throws Exception {
        String plan=createPlan();
        String calendar=mvc.perform(get("/api/v1/reminder-channels/calendar").param("profileId",profile).header("Authorization",token(a))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(calendar.contains("BEGIN:VALARM\r\nTRIGGER:PT0M"));assertTrue(calendar.contains("@medremind"));assertEquals(2,calendar.split("BEGIN:VEVENT",-1).length-1);
        mvc.perform(get("/api/v1/reminder-channels/calendar").param("profileId",profile).header("Authorization",token(b))).andExpect(status().isNotFound());
    }
    @Test void phoneRequiresVerificationAndDoesNotExposeCodeOrNumber()throws Exception {
        when(sms.configured()).thenReturn(true);AtomicReference<String> code=new AtomicReference<>();
        doAnswer(invocation->{Map<String,String> parameters=invocation.getArgument(2);code.set(parameters.get("code"));return null;}).when(sms).send(anyString(),eq("PHONE_VERIFY"),anyMap(),anyString());
        mvc.perform(put("/api/v1/reminder-channels/sms").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/reminder-channels/phone-code").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13800000000\"}")).andExpect(status().isOk()).andExpect(content().string(""));
        mvc.perform(post("/api/v1/reminder-channels/verify-phone").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("code",code.get())))).andExpect(status().isOk());
        mvc.perform(put("/api/v1/reminder-channels/sms").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/reminder-channels").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.phoneMasked").value("138****0000")).andExpect(jsonPath("$.phoneVerified").value(true)).andExpect(jsonPath("$.verification_hash").doesNotExist());
        mvc.perform(get("/api/v1/reminder-channels").header("Authorization",token(b))).andExpect(status().isOk()).andExpect(jsonPath("$.phoneMasked").value(""));
    }
    @Test void schedulerDeduplicatesInAppMessagesAndKeepsMysqlTaskStatus()throws Exception {
        String plan=createPlan();jdbc.update("UPDATE reminder_tasks SET scheduled_at=? WHERE plan_id=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusSeconds(30)),plan);
        var scheduler=new ReminderDeliveryScheduler(jdbc,notifications,sms,crypto,transactions,dispatch,prefs,true);scheduler.deliverDue();scheduler.deliverDue();
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE user_id=?",Integer.class,a.getId()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_deliveries WHERE user_id=? AND channel='IN_APP'",Integer.class,a.getId()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,plan));
    }
    @Test void reminderEndpointAlsoAcceptsPrescriptionMedicine()throws Exception {
        jdbc.update("UPDATE medicine_categories SET category_type='PRESCRIPTION' WHERE id=(SELECT category_id FROM medicines WHERE id=?)",medicine);
        var payload=new LinkedHashMap<>(plan());payload.put("profileId",profile);
        mvc.perform(post("/api/v1/reminders/otc").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.planId").isNotEmpty());
    }
    @Test void incorrectPhoneCodesLockAfterFiveAttempts()throws Exception {
        when(sms.configured()).thenReturn(true);
        mvc.perform(post("/api/v1/reminder-channels/phone-code").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13800000000\"}")).andExpect(status().isOk());
        for(int i=0;i<6;i++)mvc.perform(post("/api/v1/reminder-channels/verify-phone").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"xxxxxx\"}")).andExpect(status().isBadRequest());
        assertEquals(5,jdbc.queryForObject("SELECT verification_attempts FROM user_reminder_channels WHERE user_id=?",Integer.class,a.getId()));
        mvc.perform(get("/api/v1/reminder-channels").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.phoneVerified").value(false));
    }
}
