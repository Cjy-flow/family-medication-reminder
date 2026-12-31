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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 草稿生命周期与计划暂停/恢复的契约测试。
 *
 * 覆盖三件事：
 * 1. 草稿可以暂存（留在 PENDING）、继续编辑、丢弃（脱敏），确认后离开待办列表；
 * 2. 超过 7 天未确认的草稿由清理任务脱敏作废，认证材料不受影响；
 * 3. 暂停作废未来待服剂次、恢复按 schedule_rule 重排（时刻不能丢）。
 */
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:plandraftpause;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class PlanDraftAndPauseTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired PlanImportService imports;
    @MockitoBean PlanExtractionClient extraction;
    @MockitoBean SmsGateway sms;
    User a,b;
    String profile,medicine;

    @BeforeEach void prepare() {
        for(String role:List.of("USER","ADMIN")) if(!roles.existsById(role)) roles.save(new Role(role,role));
        a=user();b=user();
        profile=profileOf(a);
        String category=UUID.randomUUID().toString();medicine=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)",category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?, ?,1,'PUBLISHED',?)",medicine,"测试药品"+medicine,"测试药品"+medicine,category,a.getId());
    }
    private User user() {
        String id=UUID.randomUUID().toString();User u=MemberFixture.adult(new User(id,"test_"+id.substring(0,8),encoder.encode("TestPassword123"),"虚构测试用户"));u.addRole(roles.findById("USER").orElseThrow());return users.saveAndFlush(u);
    }
    private String profileOf(User user) {
        String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,profile_type,display_name,status) VALUES(?,?,?,'SELF','虚构用药档案','ACTIVE')",id,user.getId(),user.getId());return id;
    }
    private String token(User u) {return "Bearer "+jwt.create(u);}
    private JsonNode body(MvcResult result)throws Exception{return json.readTree(result.getResponse().getContentAsString());}
    private String manualDraft()throws Exception {
        var request=new LinkedHashMap<String,Object>();request.put("profileId",profile);request.put("text","虚构原始用药说明");
        return body(mvc.perform(post("/api/v1/plan-imports/manual").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isOk()).andReturn()).get("id").asText();
    }
    private Map<String,Object> plan() {
        Map<String,Object> plan = new LinkedHashMap<>(Map.of("medicineId",medicine,"medicineName","测试药品"+medicine,"dosageText","按已核对资料填写","times",List.of("08:00","20:00"),"startDate",LocalDate.now().plusDays(1).toString(),"durationDays",2,"intervalDays",1,"customOtcConfirmed",false));
        plan.put("packageSize", 30);
        plan.put("packageCount", 1);
        plan.put("quantityUnit", "片");
        plan.put("expiryDate", LocalDate.now().plusDays(200).toString());
        return plan;
    }
    private String createPlan()throws Exception {
        String draft=manualDraft();
        return body(mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(plan()))))).andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();
    }

    /* ------------------------------ 草稿生命周期 ------------------------------ */

    @Test void savingDraftPersistsEditedCandidatesAndReminderChoice()throws Exception {
        String draft=manualDraft();
        Map<String,Object> edited=new LinkedHashMap<>(plan());
        edited.put("dosageText","核对后改为每次半片");
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("plans",List.of(edited));
        request.put("startReminder",false);

        mvc.perform(put("/api/v1/plan-imports/"+draft).header("Authorization",token(a))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.candidates[0].dosageText").value("核对后改为每次半片"))
            .andExpect(jsonPath("$.startReminder").value(false))
            .andExpect(jsonPath("$.purpose").value("USER"));

        // 重新恢复草稿时读到的仍是核对后的内容，而不是最初提取的版本
        mvc.perform(get("/api/v1/plan-imports/"+draft).header("Authorization",token(a)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.candidates[0].dosageText").value("核对后改为每次半片"))
            .andExpect(jsonPath("$.startReminder").value(false));

        // 别人的草稿不能写入
        mvc.perform(put("/api/v1/plan-imports/"+draft).header("Authorization",token(b))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isNotFound());
    }

    @Test void pendingDraftIsListedEditableAndDiscardable()throws Exception {
        String draft=manualDraft();

        // 暂存：列表能看到，内容能取回
        var list=body(mvc.perform(get("/api/v1/plan-imports").header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertEquals(1,list.size());
        assertEquals(draft,list.get(0).get("id").asText());
        assertEquals("MANUAL",list.get(0).get("sourceType").asText());
        var detail=body(mvc.perform(get("/api/v1/plan-imports/"+draft).header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertEquals("虚构原始用药说明",detail.get("originalText").asText());

        // 隔离：别人的列表看不到、也删不掉
        assertEquals(0,body(mvc.perform(get("/api/v1/plan-imports").header("Authorization",token(b))).andExpect(status().isOk()).andReturn()).size());
        mvc.perform(delete("/api/v1/plan-imports/"+draft).header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/plan-imports/"+draft).header("Authorization",token(b))).andExpect(status().isNotFound());

        // 丢弃：脱敏留行，待办列表消失，确认入口也随之关闭
        mvc.perform(delete("/api/v1/plan-imports/"+draft).header("Authorization",token(a))).andExpect(status().isOk());
        var row=jdbc.queryForMap("SELECT status,original_text,image_data FROM plan_imports WHERE id=?",draft);
        assertEquals("DISCARDED",row.get("status"));
        assertEquals("",row.get("original_text"));
        assertNull(row.get("image_data"));
        assertEquals(0,body(mvc.perform(get("/api/v1/plan-imports").header("Authorization",token(a))).andExpect(status().isOk()).andReturn()).size());
        mvc.perform(get("/api/v1/plan-imports/"+draft).header("Authorization",token(a))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(plan()))))).andExpect(status().isNotFound());
    }

    @Test void confirmedDraftLeavesPendingListAndCannotBeReopened()throws Exception {
        String draft=manualDraft();
        mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(a)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("confirmed",true,"plans",List.of(plan()))))).andExpect(status().isOk());
        assertEquals("CONFIRMED",jdbc.queryForObject("SELECT status FROM plan_imports WHERE id=?",String.class,draft));
        assertEquals(0,body(mvc.perform(get("/api/v1/plan-imports").header("Authorization",token(a))).andExpect(status().isOk()).andReturn()).size());
        mvc.perform(get("/api/v1/plan-imports/"+draft).header("Authorization",token(a))).andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/plan-imports/"+draft).header("Authorization",token(a))).andExpect(status().isConflict());
    }

    @Test void stalePendingDraftsAreSanitizedButCredentialsKept()throws Exception {
        String stale=manualDraft();
        jdbc.update("UPDATE plan_imports SET created_at=? WHERE id=?",Timestamp.valueOf(LocalDateTime.now().minusDays(8)),stale);
        String credential=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plan_imports(id,owner_id,purpose,source_type,original_text,extracted_json,created_at) VALUES(?,?, 'CREDENTIAL','CREDENTIAL','医生认证材料','[]',?)",
            credential,b.getId(),Timestamp.valueOf(LocalDateTime.now().minusDays(30)));

        int cleaned=imports.discardStaleDrafts();
        assertTrue(cleaned>=1);
        var row=jdbc.queryForMap("SELECT status,original_text FROM plan_imports WHERE id=?",stale);
        assertEquals("DISCARDED",row.get("status"));
        assertEquals("",row.get("original_text"));
        // 认证材料仍由审核流程持有，不属于可清理的计划草稿
        assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM plan_imports WHERE id=?",String.class,credential));
    }

    /* ------------------------------ 暂停与恢复 ------------------------------ */

    @Test void pauseCancelsFutureTasksAndResumeRestoresSchedule()throws Exception {
        String planId=createPlan();
        // plan()：明天开始 2 天、每天 08:00 与 20:00 → 4 条未来 PENDING
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));

        var paused=body(mvc.perform(post("/api/v1/reminders/plans/"+planId+"/pause").header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertEquals(4,paused.get("cancelledTasks").asInt());
        assertNotNull(jdbc.queryForObject("SELECT paused_at FROM medication_plans WHERE id=?",java.sql.Timestamp.class,planId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));
        // 暂停后提醒列表不再有待服剂次
        var list=body(mvc.perform(get("/api/v1/reminders").param("profileId",profile).header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertEquals(0,list.size());

        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/pause").header("Authorization",token(a))).andExpect(status().isConflict());

        // 恢复：时刻必须来自 schedule_rule（此时任务全是 CANCELLED，反推拿不到 08:00/20:00）
        var resumed=body(mvc.perform(post("/api/v1/reminders/plans/"+planId+"/resume").header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertNull(jdbc.queryForObject("SELECT paused_at FROM medication_plans WHERE id=?",java.sql.Timestamp.class,planId));
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));
        assertTrue(resumed.get("added").asInt()+resumed.get("restored").asInt()>=4);
        var times=jdbc.queryForList("SELECT DISTINCT FORMATDATETIME(scheduled_at,'HH:mm') FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",String.class,planId);
        assertTrue(times.contains("08:00")&&times.contains("20:00"),"恢复后应保留原时间点，实际="+times);

        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/resume").header("Authorization",token(a))).andExpect(status().isConflict());
    }

    @Test void originalIdAndStockSurviveEditAndPauseLeavesNoPostponedParent() throws Exception {
        String id=createPlan();
        var updated=plan();
        updated.put("times",List.of("09:00"));
        String box=jdbc.queryForObject("SELECT id FROM plan_stock_boxes WHERE plan_id=?",String.class,id);
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/revision").header("Authorization",token(a))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("profileId",profile,"revision",0,"plan",updated))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(false)).andExpect(jsonPath("$.id").value(id));
        assertEquals(box,jdbc.queryForObject("SELECT id FROM plan_stock_boxes WHERE plan_id=?",String.class,id));
        String task=jdbc.queryForObject("SELECT id FROM reminder_tasks WHERE plan_id=? AND status='PENDING' ORDER BY scheduled_at LIMIT 1",String.class,id);
        jdbc.update("UPDATE reminder_tasks SET status='POSTPONED' WHERE id=?",task);
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status,source_task_id) VALUES(?,?,?,'PENDING',?)",
            java.util.UUID.randomUUID().toString(),id,LocalDate.now().plusDays(1).atTime(9,10),task);
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/pause").header("Authorization",token(a))).andExpect(status().isOk());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status IN ('PENDING','POSTPONED')",Integer.class,id));
        mvc.perform(post("/api/v1/reminders/plans/"+id+"/resume").header("Authorization",token(a))).andExpect(status().isOk());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,id));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='MISSED'",Integer.class,id));
    }

    @Test void pauseKeepsOverdueTasksAndShowsPausedInHistory()throws Exception {
        String planId=createPlan();
        // 把一条任务挪到"已过时刻仍未确认"：暂停不该把它一并作废，漏服补提醒还管这件事
        jdbc.update("UPDATE reminder_tasks SET scheduled_at=? WHERE plan_id=? AND scheduled_at=(SELECT MIN(scheduled_at) FROM reminder_tasks WHERE plan_id=?)",
            Timestamp.valueOf(LocalDateTime.now().minusMinutes(90)),planId,planId);

        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/pause").header("Authorization",token(a))).andExpect(status().isOk());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));

        // 已暂停的计划在「过往用药计划」里可见并标记为可恢复——这是暂停后的唯一稳定恢复入口
        var history=body(mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile).header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        var item=findPlan(history,planId);
        assertEquals("PAUSED",item.get("historyStatus").asText());
        assertEquals("已暂停（可恢复）",item.get("statusLabel").asText());
    }

    @Test void pauseAndResumeRequirePlanOwnership()throws Exception {
        String planId=createPlan();
        // 无关账号对档案无任何授权：404（不暴露计划是否存在）
        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/pause").header("Authorization",token(b))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/resume").header("Authorization",token(b))).andExpect(status().isNotFound());
        // 没暂停过的计划不能"恢复"
        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/resume").header("Authorization",token(a))).andExpect(status().isConflict());
    }

    @Test void saveWithoutEnablingCanBeOpenedFromPlanList()throws Exception {
        String draft=manualDraft();
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("confirmed",true);
        request.put("plans",List.of(plan()));
        request.put("startReminder",false);
        String planId=body(mvc.perform(post("/api/v1/plan-imports/"+draft+"/confirm").header("Authorization",token(a))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isOk()).andReturn()).get("planIds").get(0).asText();

        // 未勾选立即开启：计划落库，但不产生任何待服剂次
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?",Integer.class,planId));
        assertFalse(reminderEnabled(planId));

        // 计划列表（PLANS）里可见，状态为"未启用提醒"
        var plans=body(mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile)
            .param("status","PLANS").header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        var item=findPlan(plans,planId);
        assertEquals("DISABLED",item.get("historyStatus").asText());
        assertEquals("未启用提醒",item.get("statusLabel").asText());
        assertFalse(item.get("reminderEnabled").asBoolean());

        // 开启提醒：按 schedule_rule 排出未来的剂次（2 天 × 2 个时刻）
        var enabled=body(mvc.perform(post("/api/v1/reminders/plans/"+planId+"/enable")
            .header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertTrue(reminderEnabled(planId));
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));
        assertEquals(4,enabled.get("added").asInt());
        mvc.perform(post("/api/v1/reminders/plans/"+planId+"/enable").header("Authorization",token(a))).andExpect(status().isConflict());

        // 开启后进入"提醒中"页签，不再是未启用
        var active=body(mvc.perform(get("/api/v1/reminders/plan-history").param("profileId",profile)
            .param("status","ACTIVE").header("Authorization",token(a))).andExpect(status().isOk()).andReturn());
        assertEquals("ACTIVE",findPlan(active,planId).get("historyStatus").asText());
    }

    @Test void confirmDefaultsToStartingReminderForOldClients()throws Exception {
        String planId=createPlan();
        assertTrue(reminderEnabled(planId));
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND status='PENDING'",Integer.class,planId));
    }

    private boolean reminderEnabled(String planId) {
        Object value=jdbc.queryForObject("SELECT reminder_enabled FROM medication_plans WHERE id=?",Object.class,planId);
        if(value instanceof Boolean bool) return bool;
        return value instanceof Number number && number.intValue()!=0;
    }

    private JsonNode findPlan(JsonNode history,String planId) {
        for(JsonNode item:history.get("items")) if(planId.equals(item.get("id").asText())) return item;
        fail("历史计划列表里找不到 "+planId);
        return null;
    }
}
