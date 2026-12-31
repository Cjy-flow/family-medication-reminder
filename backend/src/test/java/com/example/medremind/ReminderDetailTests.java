package com.example.medremind;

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

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 消息中心链接到提醒详情的闭环：GET /reminders/{id} 必须能读历史剂次。
 *
 * 根因是把"过去的 MISSED 任务"拿到只查今日待办的列表里找，必然找不到。
 * 这条链路的断言重点不在"接口 200"，而在字段口径与列表接口一致、权限不泄漏、
 * 以及历史 MISSED 仍能补记。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:reminderdetail;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class ReminderDetailTests {

    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @MockitoBean SmsGateway sms;

    User owner;
    User stranger;
    String profileId;
    String planId;
    String medicineName;

    @BeforeEach
    void prepare() {
        jdbc.update("""
            CREATE TABLE IF NOT EXISTS missed_dose_streaks (
              profile_id VARCHAR(36) NOT NULL, plan_id VARCHAR(36) NOT NULL,
              streak_count INT NOT NULL DEFAULT 0, last_missed_at TIMESTAMP NULL,
              family_notified_2x_at TIMESTAMP NULL,
              PRIMARY KEY (profile_id, plan_id))
            """);
        for (String table : List.of("reminder_alerts", "medication_records", "reminder_tasks",
            "user_notifications", "user_reminder_channels", "care_authorizations", "family_relations",
            "medication_plans", "medication_profiles", "medicine_categories", "medicines", "missed_dose_streaks")) {
            jdbc.update("DELETE FROM " + table);
        }
        if (!roles.existsById("USER")) roles.save(new Role("USER", "USER"));
        owner = user("档案主人");
        stranger = user("无关账号");
        // 日历接口要读漏服阈值偏好，缺行会 500（与本测试的接口无关，但会掩盖路由断言）
        jdbc.update("INSERT INTO user_reminder_channels(user_id) VALUES(?)", owner.getId());
        profileId = profile(owner.getId());

        String category = UUID.randomUUID().toString();
        String medicine = UUID.randomUUID().toString();
        medicineName = "详情测试药" + medicine.substring(0, 6);
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?,?,1,'PUBLISHED',?)",
            medicine, medicineName, medicineName, category, owner.getId());

        planId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,
                                        dosage_text,frequency_text,source_type,start_date,end_date,schedule_rule)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,?,?,'SELF_OTC',?,?,'{"times":["08:00"],"durationDays":5,"intervalDays":1}')
            """, planId, profileId, medicine, owner.getId(), "每次 1 片，饭后服", "每日一次",
            java.sql.Date.valueOf(LocalDate.now().minusDays(2)),
            java.sql.Date.valueOf(LocalDate.now().plusDays(2)));
    }

    private User user(String name) {
        String id = UUID.randomUUID().toString();
        User u = MemberFixture.adult(new User(id, "detail_" + id.substring(0, 8), encoder.encode("TestPassword123"), name));
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private String profile(String ownerId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,display_name,status)
            VALUES(?,?,?,?,'SELF',?,'ACTIVE')
            """, id, ownerId, ownerId, ownerId, "虚构用药档案");
        return id;
    }

    private String task(LocalDateTime scheduled, String status) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,?)",
            id, planId, Timestamp.valueOf(scheduled), status);
        return id;
    }

    /** 持 VIEW_REMINDERS 的家属；revoked 时模拟授权已撤销 */
    private User caregiver(boolean revoked) {
        User u = user(revoked ? "已撤销家属" : "有效家属");
        String relation = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO family_relations(id,profile_id,related_user_id,relation_type,status) VALUES(?,?,?,'CHILD','ACTIVE')",
            relation, profileId, u.getId());
        jdbc.update("INSERT INTO care_authorizations(id,family_relation_id,permission_code,revoked_at) VALUES(?,?,'VIEW_REMINDERS',?)",
            UUID.randomUUID().toString(), relation, revoked ? Timestamp.valueOf(LocalDateTime.now()) : null);
        return u;
    }

    @Autowired com.example.medremind.service.CryptoService crypto;

    private JsonNode auth(String path, Map<String, String> fields) throws Exception {
        return body(mvc.perform(post("/api/v1/auth/" + path).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(fields))).andExpect(status().isOk()).andReturn());
    }

    @Test
    void smsAndWechatReadSameExistingProfileAndReminder() throws Exception {
        String phone = "13900001122";
        owner.setPhone(crypto.encrypt(phone));
        owner.setPhoneHash(crypto.lookupHash(phone));
        owner.setPhoneMasked("139****1122");
        users.saveAndFlush(owner);
        String taskId = task(LocalDateTime.now().plusHours(1), "PENDING");
        String loginCode = auth("sms/send", Map.of("phone", phone, "scene", "LOGIN")).get("demoCode").asText();
        JsonNode smsLogin = auth("login/phone", Map.of("phone", phone, "code", loginCode));
        String device = "device-" + owner.getId();
        String ticket = auth("wechat/login", Map.of("code", "wx-first", "deviceId", device)).get("bindTicket").asText();
        String bindCode = auth("sms/send", Map.of("phone", phone, "scene", "BIND")).get("demoCode").asText();
        JsonNode bound = auth("wechat/bind-phone", Map.of("phone", phone, "code", bindCode, "bindTicket", ticket));
        JsonNode direct = auth("wechat/login", Map.of("code", "wx-next", "deviceId", device)).get("session");
        for (JsonNode login : List.of(smsLogin, bound, direct)) {
            assertEquals(owner.getId(), login.get("userId").asText());
            String bearer = "Bearer " + login.get("accessToken").asText();
            JsonNode profiles = body(mvc.perform(get("/api/v1/medication-profiles").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn());
            assertEquals(profileId, profiles.get(0).get("id").asText());
            JsonNode detail = body(mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn());
            assertEquals(taskId, detail.get("id").asText());
            assertEquals(medicineName, detail.get("medicineName").asText());
        }
    }

    @Test
    void signedInWechatBindingPreservesAccountSessionProfileAndReminder() throws Exception {
        String phone = MemberFixture.phone();
        owner = MemberFixture.bindPhone(context, owner, phone);
        String taskId = task(LocalDateTime.now().plusHours(1), "PENDING");
        String code = auth("sms/send", Map.of("phone", phone, "scene", "LOGIN")).get("demoCode").asText();
        JsonNode login = auth("login/phone", Map.of("phone", phone, "code", code));
        String bearer = "Bearer " + login.path("accessToken").asText();
        String device = "signed-in-" + owner.getId();
        int usersBefore = (int) users.count();
        for (String wxCode : List.of("wx-initial", "wx-repeat")) {
            mvc.perform(post("/api/v1/me/wechat/bind").header("Authorization", bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("code", wxCode, "deviceId", device))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bound").value(true))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        }
        mvc.perform(get("/api/v1/me").header("Authorization", bearer))
            .andExpect(status().isOk()).andExpect(jsonPath("$.wechatBound").value(true));
        assertEquals(usersBefore, users.count());
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer))
            .andExpect(status().isNoContent());
        JsonNode direct = auth("wechat/login", Map.of("code", "wx-after-logout", "deviceId", device));
        assertTrue(direct.path("bound").asBoolean());
        assertEquals(owner.getId(), direct.at("/session/userId").asText());
        String wechatBearer = "Bearer " + direct.at("/session/accessToken").asText();
        JsonNode profiles = body(mvc.perform(get("/api/v1/medication-profiles").header("Authorization", wechatBearer))
            .andExpect(status().isOk()).andReturn());
        assertEquals(profileId, profiles.get(0).path("id").asText());
        mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", wechatBearer))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(taskId))
            .andExpect(jsonPath("$.medicineName").value(medicineName));
    }

    private String token(User u) { return "Bearer " + jwt.create(u); }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    @Test
    void pastMissedTaskIsReadableByIdButNotInTodayList() throws Exception {
        String taskId = task(LocalDate.now().minusDays(1).atTime(8, 0), "MISSED");

        JsonNode detail = body(mvc.perform(get("/api/v1/reminders/" + taskId)
                .header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn());
        assertEquals(taskId, detail.get("id").asText());
        assertEquals("MISSED", detail.get("status").asText());
        assertEquals(medicineName, detail.get("medicineName").asText());
        assertEquals("虚构用药档案", detail.get("profileName").asText());
        assertTrue(detail.get("dosageText").asText().contains("每次 1 片"), "剂量字段要与列表接口一致");
        assertFalse(detail.get("sourceLabel").asText().isBlank(), "来源文案应由服务端装饰");
        assertEquals(LocalDate.now().minusDays(2).toString(), detail.get("startDate").asText());

        // 证明根因：这条任务在"今日待办"列表里确实查不到
        String list = mvc.perform(get("/api/v1/reminders").header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(list.contains(taskId), "历史 MISSED 不应出现在今日待办列表");
    }

    @Test
    void futureAndAlreadyPassedPendingTasksAreReadable() throws Exception {
        String future = task(LocalDate.now().plusDays(1).atTime(8, 0), "PENDING");
        String passed = task(LocalDate.now().atTime(0, 1), "PENDING");
        for (String id : List.of(future, passed)) {
            mvc.perform(get("/api/v1/reminders/" + id).header("Authorization", token(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id").value(id));
        }
    }

    @Test
    void permissionIsCheckedAgainstTaskProfileNotCurrentProfile() throws Exception {
        String taskId = task(LocalDate.now().minusDays(1).atTime(8, 0), "MISSED");

        mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", token(stranger)))
            .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", token(caregiver(false))))
            .andExpect(status().isOk());

        mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", token(caregiver(true))))
            .andExpect(status().isNotFound());

        JsonNode missing = body(mvc.perform(get("/api/v1/reminders/" + UUID.randomUUID())
                .header("Authorization", token(owner)))
            .andExpect(status().isNotFound()).andReturn());
        assertEquals("REMINDER_NOT_FOUND", missing.get("code").asText());
    }

    @Test
    void cancelledTaskAndTaskOfDeletedPlanStayReadableForTraceability() throws Exception {
        String cancelled = task(LocalDate.now().minusDays(1).atTime(8, 0), "CANCELLED");
        JsonNode row = body(mvc.perform(get("/api/v1/reminders/" + cancelled)
                .header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn());
        assertEquals("CANCELLED", row.get("status").asText());
        mvc.perform(post("/api/v1/reminders/" + cancelled + "/actions")
                .header("Authorization", token(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("action", "TAKEN"))))
            .andExpect(status().isConflict());

        jdbc.update("UPDATE medication_plans SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", planId);
        String fromDeletedPlan = task(LocalDate.now().minusDays(2).atTime(8, 0), "COMPLETED");
        JsonNode afterDelete = body(mvc.perform(get("/api/v1/reminders/" + fromDeletedPlan)
                .header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn());
        assertFalse(afterDelete.get("planDeletedAt").isNull(), "计划软删除后历史剂次仍可追溯");
    }

    @Test
    void missedTaskCanBeMadeUpAfterOpeningDetail() throws Exception {
        String taskId = task(LocalDate.now().minusDays(1).atTime(8, 0), "MISSED");
        // 自动记漏服时留下的原始记录：补记只追加，不覆盖它
        jdbc.update("INSERT INTO medication_records(id,reminder_task_id,action,medicine_name,actor_id,actor_role,note) "
            + "VALUES(?,?,'MISSED',?,?,'SYSTEM','超时自动记录')",
            UUID.randomUUID().toString(), taskId, medicineName, owner.getId());

        mvc.perform(get("/api/v1/reminders/" + taskId).header("Authorization", token(owner)))
            .andExpect(status().isOk());

        mvc.perform(post("/api/v1/reminders/" + taskId + "/actions")
                .header("Authorization", token(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("action", "TAKEN", "note", "漏服后补记"))))
            .andExpect(status().isOk());

        JsonNode after = body(mvc.perform(get("/api/v1/reminders/" + taskId)
                .header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn());
        assertEquals("COMPLETED", after.get("status").asText());

        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=? AND action='MISSED'", taskId));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=? AND action='TAKEN' AND note='漏服后补记'", taskId));
    }

    @Test
    void literalRoutesAreNotSwallowedByIdVariable() throws Exception {
        MvcResult calendar = mvc.perform(get("/api/v1/reminders/calendar")
                .header("Authorization", token(owner)))
            .andExpect(status().isOk()).andReturn();
        assertEquals("calendar", ((org.springframework.web.method.HandlerMethod) calendar.getHandler())
            .getMethod().getName());
        mvc.perform(get("/api/v1/reminders/plan-history")
                .param("profileId", profileId)
                .header("Authorization", token(owner)))
            .andExpect(status().isOk());
    }
}
