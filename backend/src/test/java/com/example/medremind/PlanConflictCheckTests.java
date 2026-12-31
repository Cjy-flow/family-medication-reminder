package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:planconflict;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class PlanConflictCheckTests {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;

    User owner;
    String profileId;
    String medicineA;
    String medicineB;
    String genericA;
    String genericB;

    @BeforeEach
    void prepare() {
        for (String role : List.of("USER", "ADMIN")) {
            if (!roles.existsById(role)) roles.save(new Role(role, role));
        }
        owner = user("测试本人");
        profileId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id, owner_user_id, primary_contact_user_id, profile_type,
                display_name, status)
            VALUES (?,?,?,'SELF','虚构用药档案','ACTIVE')
            """, profileId, owner.getId(), owner.getId());
        String category = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id, category_type, status, active_version) VALUES (?,'OTC','ACTIVE',1)", category);
        genericA = "华法林" + shortId();
        genericB = "阿司匹林" + shortId();
        medicineA = medicine(category, "测试药A" + shortId(), genericA);
        medicineB = medicine(category, "测试药B" + shortId(), genericB);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private User user(String name) {
        String id = UUID.randomUUID().toString();
        User user = MemberFixture.adult(new User(id, "test_" + id.substring(0, 8), encoder.encode("TestPassword123"), name));
        user.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(user);
    }

    private String medicine(String category, String name, String generic) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medicines(id, generic_name, display_name, category_id, category_version, status, created_by)
            VALUES (?,?,?,?,1,'PUBLISHED',?)
            """, id, generic, name, category, owner.getId());
        return id;
    }

    private String token(User user) {
        return "Bearer " + jwt.create(user);
    }

    private Map<String, Object> candidate(String medicineId, String medicineName, String startDate,
                                          int durationDays, List<String> times) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("medicineId", medicineId);
        plan.put("medicineName", medicineName);
        plan.put("dosageText", "饭后服，每次 1 片");
        plan.put("times", times);
        plan.put("startDate", startDate);
        plan.put("durationDays", durationDays);
        plan.put("intervalDays", 1);
        plan.put("customOtcConfirmed", false);
        plan.put("packageSize", 30);
        plan.put("packageCount", 1);
        plan.put("quantityUnit", "片");
        plan.put("expiryDate", LocalDate.now().plusDays(200).toString());
        return plan;
    }

    private void insertActivePlan(String planId, String medicineId, LocalDate start, int days,
                                  String time, boolean reminderEnabled) {
        String rule = "{\"times\":[\"" + time + "\"],\"intervalDays\":1,\"durationDays\":" + days + "}";
        jdbc.update("""
            INSERT INTO medication_plans(id, profile_id, medicine_id, source_type, created_by,
                dosage_text, frequency_text, schedule_rule, start_date, end_date, status,
                care_pending, reminder_enabled, created_at)
            VALUES (?,?,?,'GUARDIAN_OTC',?,?,?,?,?,?,'ACTIVE',0,?,CURRENT_TIMESTAMP)
            """, planId, profileId, medicineId, owner.getId(), "饭后服，每次 1 片", "每日 1 次", rule,
            Date.valueOf(start), Date.valueOf(start.plusDays(days - 1L)), reminderEnabled ? 1 : 0);
    }

    @Test void identicalOneTimeDosesAreNotAdjacentCourses() throws Exception {
        LocalDate start=LocalDate.now().plusDays(1);
        insertActivePlan(UUID.randomUUID().toString(),medicineA,start,1,"09:00",true);
        var result=check(null,List.of(candidate(medicineA,"同一药品",start.toString(),1,List.of("09:00"))));
        assertEquals(1,result.path("conflicts").size());
    }

    @Test void resumeAndEnableRecheckOtherActivePlans() throws Exception {
        LocalDate start=LocalDate.now().plusDays(1);
        String paused=UUID.randomUUID().toString(), off=UUID.randomUUID().toString();
        insertActivePlan(paused,medicineA,start,7,"09:00",true);
        jdbc.update("UPDATE medication_plans SET paused_at=CURRENT_TIMESTAMP WHERE id=?",paused);
        insertActivePlan(off,medicineA,start,7,"09:00",false);
        insertActivePlan(UUID.randomUUID().toString(),medicineA,start,7,"09:00",true);
        for (String endpoint : List.of(paused+"/resume", off+"/enable")) {
            var result=mvc.perform(post("/api/v1/reminders/plans/"+endpoint).header("Authorization",token(owner)))
                .andExpect(status().isConflict()).andReturn();
            assertEquals("PLAN_CONFLICT",json.readTree(result.getResponse().getContentAsString()).path("code").asText());
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id IN (?,?)",Integer.class,paused,off));
    }

    private JsonNode check(String excludePlanId, List<Map<String, Object>> plans) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("profileId", profileId);
        if (excludePlanId != null) payload.put("excludePlanId", excludePlanId);
        payload.put("plans", plans);
        MvcResult result = mvc.perform(post("/api/v1/reminders/plan-conflicts/check")
                .header("Authorization", token(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void sameMedicineTouchingAtNoonIsWarningNotHardConflict() throws Exception {
        LocalDate firstDay = LocalDate.now().plusDays(1);
        String existingId = UUID.randomUUID().toString();
        insertActivePlan(existingId, medicineA, firstDay, 10, "12:00", true);

        // 1 日到 10 日中午结束，另一个计划同日中午开始：首尾相接，发出安全间隔警告
        LocalDate secondStart = firstDay.plusDays(9);
        JsonNode result = check(null, List.of(candidate(medicineA, "测试药A" + shortId(),
            secondStart.toString(), 10, List.of("12:00"))));
        assertTrue(result.path("conflicts").isEmpty(), "首尾相接不应作为重叠硬拦截");
        assertEquals(1, result.path("warnings").size());
        assertEquals("SAME_MEDICINE_INTERVAL", result.path("warnings").get(0).path("code").asText());
        assertTrue(result.path("warnings").get(0).path("message").asText().contains("首尾时刻相接"));

        // 两个计划都在 10 日中午服药，实际时段已重叠：作为硬冲突返回
        LocalDate overlapStart = firstDay.plusDays(8);
        JsonNode overlap = check(null, List.of(candidate(medicineA, "测试药A" + shortId(),
            overlapStart.toString(), 5, List.of("12:00"))));
        assertEquals(1, overlap.path("conflicts").size());
        assertEquals("SAME_MEDICINE_OVERLAP", overlap.path("conflicts").get(0).path("code").asText());
    }

    @Test
    void sameMedicineSeparateCyclesWarnsOnlyWhenGapUnder24Hours() throws Exception {
        LocalDate firstDay = LocalDate.now().plusDays(1);
        String existingId = UUID.randomUUID().toString();
        insertActivePlan(existingId, medicineA, firstDay, 10, "12:00", true);
        LocalDate end = firstDay.plusDays(9);

        // 次日中午开始：间隔 24 小时，不警告
        JsonNode far = check(null, List.of(candidate(medicineA, "测试药A" + shortId(),
            end.plusDays(1).toString(), 5, List.of("12:00"))));
        assertTrue(far.path("conflicts").isEmpty());
        assertTrue(far.path("warnings").isEmpty());

        // 当天下午开始：同药计划间隔过短，警告
        JsonNode close = check(null, List.of(candidate(medicineA, "测试药A" + shortId(),
            end.toString(), 5, List.of("18:00"))));
        assertEquals(1, close.path("warnings").size());
        assertEquals("SAME_MEDICINE_INTERVAL", close.path("warnings").get(0).path("code").asText());
    }

    @Test
    void differentMedicinesAdjacentCyclesWarnWhenInteractionKnown() throws Exception {
        jdbc.update("""
            INSERT INTO medicine_interactions(id, medicine_id, interacting_generic, risk_level,
                summary, advice, source_title, source_version, status)
            VALUES (?,?,?, 'HIGH', '同服可能增加出血风险', '请遵医嘱核对', '虚构药品说明书', '2026版', 'ACTIVE')
            """, UUID.randomUUID().toString(), medicineA, genericB);

        LocalDate firstDay = LocalDate.now().plusDays(1);
        String existingId = UUID.randomUUID().toString();
        insertActivePlan(existingId, medicineA, firstDay, 10, "12:00", true);
        LocalDate end = firstDay.plusDays(9);

        // A 在 10 日中午结束，B 在 10 日下午开始：衔接不足 24 小时且有相互作用
        JsonNode transition = check(null, List.of(candidate(medicineB, "测试药B" + shortId(),
            end.toString(), 5, List.of("15:00"))));
        assertTrue(transition.path("conflicts").isEmpty());
        assertEquals(1, transition.path("warnings").size());
        assertEquals("INTERACTION_TRANSITION", transition.path("warnings").get(0).path("code").asText());
        assertTrue(transition.path("warnings").get(0).path("message").asText().contains("换药衔接"));

        // 同一时段两块药同服：同一用药周期药效冲突
        JsonNode sameCycle = check(null, List.of(candidate(medicineB, "测试药B" + shortId(),
            firstDay.plusDays(2).toString(), 3, List.of("18:00"))));
        assertEquals(1, sameCycle.path("warnings").size());
        assertEquals("INTERACTION_SAME_CYCLE", sameCycle.path("warnings").get(0).path("code").asText());

        // 间隔超过 24 小时再开始，不再发衔接警告
        JsonNode far = check(null, List.of(candidate(medicineB, "测试药B" + shortId(),
            end.plusDays(1).toString(), 5, List.of("18:00"))));
        assertTrue(far.path("warnings").isEmpty());
    }

    @Test
    void batchWithMultipleNewPlansChecksInternalConflicts() throws Exception {
        LocalDate start = LocalDate.now().plusDays(1);
        String nameA = jdbc.queryForObject("SELECT display_name FROM medicines WHERE id=?", String.class, medicineA);
        String nameB = jdbc.queryForObject("SELECT display_name FROM medicines WHERE id=?", String.class, medicineB);
        // 同一批补充两条 A 药，首尾相接：只提醒；重叠：阻断
        JsonNode adjacent = check(null, List.of(
            candidate(medicineA, nameA, start.toString(), 5, List.of("12:00")),
            candidate(medicineA, nameA, start.plusDays(4).toString(), 5, List.of("12:00"))));
        assertTrue(adjacent.path("conflicts").isEmpty());
        assertEquals(1, adjacent.path("warnings").size());

        JsonNode overlap = check(null, List.of(
            candidate(medicineA, nameA, start.toString(), 5, List.of("12:00")),
            candidate(medicineA, nameA, start.plusDays(3).toString(), 5, List.of("12:00"))));
        assertEquals(1, overlap.path("conflicts").size());
        // 同批新增不同药且互相作用、时间重叠时应告警
        jdbc.update("""
            INSERT INTO medicine_interactions(id, medicine_id, interacting_generic, risk_level,
                summary, advice, source_title, source_version, status)
            VALUES (?,?,?, 'MEDIUM', '虚构相互作用摘要', '虚构建议', '虚构说明书', 'v1', 'ACTIVE')
            """, UUID.randomUUID().toString(), medicineA, genericB);
        JsonNode interaction = check(null, List.of(
            candidate(medicineA, nameA, start.toString(), 5, List.of("08:00")),
            candidate(medicineB, nameB, start.plusDays(1).toString(), 5, List.of("08:00"))));
        assertEquals(1, interaction.path("warnings").size());
        assertEquals("INTERACTION_SAME_CYCLE", interaction.path("warnings").get(0).path("code").asText());
    }

    @Test
    void caregiverWithGrantedPermissionsCanPauseEditAndStopSavedPlans() throws Exception {
        User caregiver = user("测试照护人");
        String relationId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_relations(id, profile_id, related_user_id, relation_type, status,
                confirmed_by, confirmed_at)
            VALUES (?,?,?,'RELATIVE','ACTIVE',?,CURRENT_TIMESTAMP)
            """, relationId, profileId, caregiver.getId(), owner.getId());
        for (String code : List.of("VIEW_PROFILE", "VIEW_REMINDERS", "ADD_OTC_REMINDER",
            "EDIT_PLAN_MEDICINE", "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS", "DELETE_OWN_REMINDER")) {
            jdbc.update("""
                INSERT INTO care_authorizations(id, family_relation_id, permission_code, granted_by, granted_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                """, UUID.randomUUID().toString(), relationId, code, owner.getId());
        }
        LocalDate start = LocalDate.now().plusDays(1);
        String activeId = UUID.randomUUID().toString();
        insertActivePlan(activeId, medicineA, start, 10, "08:00", true);
        String savedId = UUID.randomUUID().toString();
        insertActivePlan(savedId, medicineB, start.plusDays(20), 5, "08:00", false);

        // 详情返回照护人可用的暂停/编辑/停止标记
        mvc.perform(get("/api/v1/reminders/plan-history/" + activeId).header("Authorization", token(caregiver)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canStop").value(true))
            .andExpect(jsonPath("$.canManage").value(true))
            .andExpect(jsonPath("$.canTerminate").value(true));

        // 暂停当前执行中的计划
        mvc.perform(post("/api/v1/reminders/plans/" + activeId + "/pause").param("profileId", profileId)
                .header("Authorization", token(caregiver)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.planId").value(activeId));

        // 编辑当前计划：只调整周期，按授权直接生效（该计划为本人录入、无发送人）
        String nameA = jdbc.queryForObject("SELECT display_name FROM medicines WHERE id=?", String.class, medicineA);
        Map<String, Object> next = candidate(medicineA, nameA, start.toString(), 7, List.of("08:00"));
        next.put("intervalDays", 1);
        MvcResult revised = mvc.perform(post("/api/v1/reminders/plans/" + activeId + "/revision")
                .header("Authorization", token(caregiver)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "revision", 0, "plan", next))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(false)).andReturn();
        assertNotNull(revised.getResponse().getContentAsString());
        String updatedRule = jdbc.queryForObject(
            "SELECT schedule_rule FROM medication_plans WHERE id=?", String.class, activeId);
        assertEquals(7, json.readTree(updatedRule).path("durationDays").asInt());

        // 停止已保存尚未执行的计划（未启用提醒）
        mvc.perform(post("/api/v1/reminders/plans/" + savedId + "/stop").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "revision", 0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("STOPPED"));
        assertEquals("STOPPED", jdbc.queryForObject(
            "SELECT status FROM medication_plans WHERE id=?", String.class, savedId));
    }

    @Test
    void serverStillBlocksOverlappingSameMedicineOnConfirm() throws Exception {
        LocalDate start = LocalDate.now().plusDays(1);
        String first = saveDirectPlan(start, 5, List.of("12:00"));
        assertNotNull(first);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("confirmed", true);
        payload.put("plans", List.of(candidate(medicineA,
            jdbc.queryForObject("SELECT display_name FROM medicines WHERE id=?", String.class, medicineA),
            start.plusDays(2).toString(), 5, List.of("12:00"))));
        // 直接复用同一份草稿确认：触发保存端的重叠硬冲突
        String draft = manualDraft();
        mvc.perform(post("/api/v1/plan-imports/" + draft + "/confirm")
                .header("Authorization", token(owner)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PLAN_CONFLICT"));
    }

    private String manualDraft() throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("profileId", profileId);
        req.put("text", "虚构原始用药资料");
        MvcResult result = mvc.perform(post("/api/v1/plan-imports/manual")
                .header("Authorization", token(owner)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(req)))
            .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("id").asText();
    }

    private String saveDirectPlan(LocalDate start, int days, List<String> times) throws Exception {
        String draft = manualDraft();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("confirmed", true);
        payload.put("plans", List.of(candidate(medicineA,
            jdbc.queryForObject("SELECT display_name FROM medicines WHERE id=?", String.class, medicineA),
            start.toString(), days, times)));
        MvcResult result = mvc.perform(post("/api/v1/plan-imports/" + draft + "/confirm")
                .header("Authorization", token(owner)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("planIds").get(0).asText();
    }
}