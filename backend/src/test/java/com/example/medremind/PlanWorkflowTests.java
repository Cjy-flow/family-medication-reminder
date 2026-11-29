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
    User a,b,doctor;
    String profile,otherProfile,medicine,institution,doctorProfile;
    @BeforeEach void prepare() {
        for(String role:List.of("USER","DOCTOR","ADMIN")) if(!roles.existsById(role))roles.save(new Role(role,role));
        a=user("USER");b=user("USER");doctor=user("DOCTOR");
        profile=profile(a);otherProfile=profile(b);institution=UUID.randomUUID().toString();doctorProfile=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medical_institutions(id,name,institution_code,status,institution_type) VALUES(?,?,?,'ACTIVE','CLINIC')",institution,"测试诊所",UUID.randomUUID().toString());
        jdbc.update("INSERT INTO doctor_profiles(id,user_id,real_name,status,valid_from,valid_to,applied_role) VALUES(?,?,?,'APPROVED',?,?,'DOCTOR')",doctorProfile,doctor.getId(),"测试医生",java.sql.Date.valueOf(LocalDate.now().minusDays(1)),java.sql.Date.valueOf(LocalDate.now().plusDays(30)));
        jdbc.update("INSERT INTO doctor_institution_bindings(id,doctor_id,institution_id,status,is_primary) VALUES(?,?,?,'APPROVED',TRUE)",UUID.randomUUID().toString(),doctorProfile,institution);
        String category=UUID.randomUUID().toString();medicine=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)",category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?, ?,1,'PUBLISHED',?)",medicine,"测试药品"+medicine,"测试药品"+medicine,category,a.getId());
    }
    private User user(String role) {
        String id=UUID.randomUUID().toString();User u=new User(id,"test_"+id.substring(0,8),encoder.encode("TestPassword123"),"虚构测试用户");u.addRole(roles.findById(role).orElseThrow());return users.saveAndFlush(u);
    }
    private String profile(User user) {
        String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,profile_type,display_name,status) VALUES(?,?,?,'SELF','虚构用药档案','ACTIVE')",id,user.getId(),user.getId());return id;
    }
    private String token(User u) {return "Bearer "+jwt.create(u);}
    private Map<String,Object> plan() {return Map.of("medicineId",medicine,"medicineName","测试药品"+medicine,"dosageText","按已核对资料填写","times",List.of("08:00"),"startDate",LocalDate.now().plusDays(1).toString(),"durationDays",2,"intervalDays",1,"customOtcConfirmed",false);}
    private JsonNode body(MvcResult result)throws Exception{return json.readTree(result.getResponse().getContentAsString());}
    private String manual(User u,boolean doctorMode)throws Exception {
        var request=new LinkedHashMap<String,Object>();request.put("profileId",profile);request.put("doctorMode",doctorMode);request.put("text","虚构原始用药说明");
        return body(mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(u)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isOk()).andReturn()).get("id").asText();
    }
    private ResultActions confirm(User u,String id,boolean doctorMode)throws Exception {
        return mvc.perform(post("/api/v1/plan-imports/"+id+"/confirm").header("Authorization",token(u)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"recipientUsername",a.getUsername(),"plans",List.of(plan())))));
    }
    private String createPlan()throws Exception{return body(confirm(a,manual(a,false),false).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();}
    @Test void manualConfirmationCreatesRealTasksOnceAndKeepsOrigin()throws Exception {
        String draft=manual(a,false);
        String first=body(confirm(a,draft,false).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        String second=body(confirm(a,draft,false).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        assertEquals(first,second);assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?",Integer.class,first));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM doctor_plan_invitations WHERE doctor_user_id=?",Integer.class,a.getId()));
        mvc.perform(get("/api/v1/plans/"+first+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.originalText").value("虚构原始用药说明"));
        mvc.perform(get("/api/v1/plans/"+first+"/origin").header("Authorization",token(b))).andExpect(status().isNotFound());
        confirm(b,draft,false).andExpect(status().isNotFound());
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
        p.put("totalQuantity",30);
        p.put("quantityUnit","片");
        p.put("expiryDate",LocalDate.now().plusDays(200).toString());

        String draft=manual(a,false);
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

    @Test void selfPurposeCannotUseManagedDependentProfileEvenWithPermission()throws Exception {
        String source=manual(a,false);
        jdbc.update("UPDATE medication_profiles SET owner_user_id=NULL,profile_type='DEPENDENT' WHERE id=?",profile);
        // Primary contact retains permission, but it is not the account holder's own medication plan.
        confirm(a,source,false).andExpect(status().isBadRequest());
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
        assertEquals("虚构语音转写原文",jdbc.queryForObject("SELECT original_text FROM plan_imports WHERE id=?",String.class,id));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
        confirm(b,id,false).andExpect(status().isNotFound());
    }
    @Test void noConsentNoPermissionAndInvalidImageNeverCallModel()throws Exception {
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","LONG_TEXT").param("text","虚构文字").header("Authorization",token(a))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/plan-imports/extract").param("profileId",profile).param("sourceType","LONG_TEXT").param("consent","true").param("text","虚构文字").header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(multipart("/api/v1/plan-imports/extract").file(new MockMultipartFile("file","bad.png","image/png","not-an-image".getBytes())).param("profileId",profile).param("sourceType","PAPER").param("consent","true").header("Authorization",token(a))).andExpect(status().isBadRequest());
        verifyNoInteractions(extraction);
    }
    private String familyDraft()throws Exception {
        return body(mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(b)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"familyMode\":true,\"text\":\"已核对的非处方药说明\"}")).andExpect(status().isOk()).andReturn()).get("id").asText();
    }
    private String familyCode()throws Exception {
        return body(confirm(b,familyDraft(),false).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
    }
    @Test void familyCodeTransfersCompletePlanOnceWithoutGrantingPrivateAccess()throws Exception {
        String code=familyCode();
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
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM patient_doctor_relations WHERE profile_id=?",Integer.class,profile));
        mvc.perform(get("/api/v1/plans/"+id+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.providerType").value("FAMILY_OTC"));
        mvc.perform(get("/api/v1/plans/"+id+"/origin").header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/plan-codes").header("Authorization",token(b))).andExpect(status().isOk()).andExpect(jsonPath("$[0].inviteCode").value(code)).andExpect(jsonPath("$[0].acceptedPlans").doesNotExist()).andExpect(jsonPath("$[0].plans[0].medicineName").value("测试药品"+medicine));
        mvc.perform(get("/api/v1/plan-codes").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void familyCodeRemainsBoundToAccountWhenUsernameChanges()throws Exception {
        String code=familyCode(),old=a.getUsername();
        jdbc.update("UPDATE users SET username=? WHERE id=?","renamed_"+UUID.randomUUID().toString().substring(0,8),a.getId());
        jdbc.update("UPDATE users SET username=? WHERE id=?",old,doctor.getId());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(doctor))).andExpect(status().isNotFound());
    }
    @Test void familyCodeRejectsNonexistentSelfAndAmbiguousPurpose()throws Exception {
        String draft=familyDraft();
        for(String name:List.of(b.getUsername(),"missing_"+UUID.randomUUID().toString().substring(0,8)))
            mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(b)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"recipientUsername",name,"plans",List.of(plan()))))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(doctor)).contentType(MediaType.APPLICATION_JSON).content("{\"familyMode\":true,\"doctorMode\":true,\"text\":\"test\"}")).andExpect(status().isBadRequest());
    }
    @Test void familyCodeRechecksOtcAtGenerationAndAcceptance()throws Exception {
        String category=jdbc.queryForObject("SELECT category_id FROM medicines WHERE id=?",String.class,medicine);
        jdbc.update("UPDATE medicine_categories SET category_type='RX' WHERE id=?",category);
        confirm(b,familyDraft(),false).andExpect(status().isBadRequest());
        jdbc.update("UPDATE medicine_categories SET category_type='OTC' WHERE id=?",category);
        String code=familyCode();
        jdbc.update("UPDATE medicine_categories SET category_type='RX' WHERE id=?",category);
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",profile,"confirmed",true)))).andExpect(status().isBadRequest());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
    }
    @Test void normalUserCannotCreateDoctorInvitation()throws Exception {
        mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"doctorMode\":true,\"text\":\"fake\"}")).andExpect(status().isForbidden());
    }
    @Test void invitationIsBoundToPatientAndCreatesUneditableDoctorSourceOnce()throws Exception {
        String source=manual(doctor,true);String code=body(confirm(doctor,source,true).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.institutionName").value("测试诊所"));
        String path="/api/v1/plan-invitations/"+code+"/accept";String payload=json.writeValueAsString(Map.of("profileId",profile,"confirmed",true));
        String first=body(mvc.perform(post(path).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        mvc.perform(post(path).header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk()).andExpect(jsonPath("$.planIds[0]").value(first));
        assertEquals("DOCTOR_PRESCRIPTION",jdbc.queryForObject("SELECT source_type FROM medication_plans WHERE id=?",String.class,first));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM patient_doctor_relations WHERE doctor_id=? AND profile_id=? AND status='ACTIVE'",Integer.class,doctorProfile,profile));
    }
    @Test void expiredInvitationAndRevokedDoctorCannotBeAccepted()throws Exception {
        String code=body(confirm(doctor,manual(doctor,true),true).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
        jdbc.update("UPDATE doctor_plan_invitations SET expires_at=? WHERE invite_code=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)),code);
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isNotFound());
        jdbc.update("UPDATE doctor_plan_invitations SET expires_at=? WHERE invite_code=?",java.sql.Timestamp.valueOf(LocalDateTime.now().plusHours(1)),code);
        jdbc.update("UPDATE doctor_profiles SET status='REJECTED' WHERE id=?",doctorProfile);
        mvc.perform(get("/api/v1/plan-invitations/"+code).header("Authorization",token(a))).andExpect(status().isForbidden());
    }
    @Test void prescriptionMedicineCannotBeImportedThroughUserDraft()throws Exception {
        jdbc.update("UPDATE medicine_categories SET category_type='PRESCRIPTION' WHERE id=(SELECT category_id FROM medicines WHERE id=?)",medicine);
        confirm(a,manual(a,false),false).andExpect(status().isBadRequest());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans WHERE profile_id=?",Integer.class,profile));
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
        var scheduler=new ReminderDeliveryScheduler(jdbc,notifications,sms,crypto,transactions,true);scheduler.deliverDue();scheduler.deliverDue();
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE user_id=?",Integer.class,a.getId()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_deliveries WHERE user_id=?",Integer.class,a.getId()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,plan));
    }
    @Test void doctorRevisionRequiresPatientAcceptanceAndRetainsOldFacts()throws Exception {
        String code=body(confirm(doctor,manual(doctor,true),true).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
        String accept=json.writeValueAsString(Map.of("profileId",profile,"confirmed",true));
        String old=body(mvc.perform(post("/api/v1/plan-invitations/"+code+"/accept").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(accept)).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        List<String> tasks=jdbc.queryForList("SELECT id FROM reminder_tasks WHERE plan_id=? ORDER BY scheduled_at",String.class,old);
        jdbc.update("UPDATE reminder_tasks SET status='COMPLETED' WHERE id=?",tasks.get(0));
        // 医生计划详情端点已随医生角色下线；修订信息改由计划码预览，不再有医生专属视图
        mvc.perform(get("/api/v1/doctor/plans/"+old).header("Authorization",token(doctor))).andExpect(status().isNotFound());
        String draft=manual(doctor,true);
        String revision=body(mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(doctor)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"recipientUsername",a.getUsername(),"plans",List.of(plan()),"replacesPlanId",old)))).andExpect(status().isOk()).andReturn()).get("inviteCode").asText();
        assertEquals("ACTIVE",jdbc.queryForObject("SELECT status FROM medication_plans WHERE id=?",String.class,old));
        mvc.perform(get("/api/v1/plan-invitations/"+revision).header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.isRevision").value(true));
        String updated=body(mvc.perform(post("/api/v1/plan-invitations/"+revision+"/accept").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(accept)).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
        assertEquals("STOPPED",jdbc.queryForObject("SELECT status FROM medication_plans WHERE id=?",String.class,old));
        assertEquals("COMPLETED",jdbc.queryForObject("SELECT status FROM reminder_tasks WHERE id=?",String.class,tasks.get(0)));
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM reminder_tasks WHERE id=?",String.class,tasks.get(1)));
        mvc.perform(get("/api/v1/plans/"+updated+"/origin").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.previousPlanId").value(old));
    }
    @Test void oldOtcEndpointAlsoRejectsPrescriptionMedicine()throws Exception {
        jdbc.update("UPDATE medicine_categories SET category_type='PRESCRIPTION' WHERE id=(SELECT category_id FROM medicines WHERE id=?)",medicine);
        var payload=new LinkedHashMap<>(plan());payload.put("profileId",profile);
        mvc.perform(post("/api/v1/reminders/otc").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload))).andExpect(status().isForbidden());
    }
    @Test void incorrectPhoneCodesLockAfterFiveAttempts()throws Exception {
        when(sms.configured()).thenReturn(true);
        mvc.perform(post("/api/v1/reminder-channels/phone-code").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13800000000\"}")).andExpect(status().isOk());
        for(int i=0;i<6;i++)mvc.perform(post("/api/v1/reminder-channels/verify-phone").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"xxxxxx\"}")).andExpect(status().isBadRequest());
        assertEquals(5,jdbc.queryForObject("SELECT verification_attempts FROM user_reminder_channels WHERE user_id=?",Integer.class,a.getId()));
        mvc.perform(get("/api/v1/reminder-channels").header("Authorization",token(a))).andExpect(status().isOk()).andExpect(jsonPath("$.phoneVerified").value(false));
    }
}
