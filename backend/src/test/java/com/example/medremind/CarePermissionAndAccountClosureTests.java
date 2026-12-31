package com.example.medremind;

import com.example.medremind.ai.PlanExtractionClient;
import com.example.medremind.domain.Role;
import com.example.medremind.domain.SystemActor;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.ClosedAccountCleanup;
import com.example.medremind.service.CryptoService;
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
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 照护权限隔离与账号注销保护验收测试（独立 H2 内存库）。
 *
 * 覆盖：双方存在有效照护关系时不得注销、多段关系全部解除、被照护人单方解除并恢复权限、
 * 照护人不能自授权、逐项授权/撤权即时生效、本人受照护管理时的结构修改限制与例外授权、
 * 日常服药动作和紧急停止提醒不受限、原创建人注销后已交接数据完整保留，以及历史注销清理遵守同样保护。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:careclosure;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class CarePermissionAndAccountClosureTests {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired CryptoService crypto;
    @Autowired ClosedAccountCleanup cleanup;
    @MockitoBean PlanExtractionClient extraction;
    @MockitoBean SmsGateway sms;

    User admin;
    String medicine;
    String medicine2;

    @BeforeEach void prepare() {
        for (String role : List.of("USER", "ADMIN")) {
            if (!roles.existsById(role)) roles.save(new Role(role, role));
        }
        admin = user("目录管理员");
        medicine = medicine("测试药品A");
        medicine2 = medicine("测试药品B");
    }

    /* ---------------------------- 一、账号注销限制 ---------------------------- */

    @Test void bothSidesAreBlockedFromClosingWhileRelationIsActiveAndPreflightListsEntry() throws Exception {
        User caregiver = user("照护人");
        User cared = user("被照护人");
        String profile = profile(cared, "张大爷的档案", "张大爷");
        String relationId = relation(caregiver, cared, profile);

        JsonNode caregiverPreflight = body(mvc.perform(get("/api/v1/me/account-closure")
                .header("Authorization", token(caregiver)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canCloseAccount").value(false))
            .andExpect(jsonPath("$.activeRelationCount").value(1))
            .andReturn());
        assertEquals("CAREGIVER", caregiverPreflight.at("/activeRelations/0/myRole").asText());
        assertEquals("/api/v1/family/relations/" + relationId, caregiverPreflight.at("/activeRelations/0/revokeUrl").asText());
        assertTrue(caregiverPreflight.get("message").asText().contains("尚未解除"));

        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ACCOUNT_HAS_ACTIVE_CARE_RELATIONS"));
        assertTrue(userExists(caregiver.getId()), "照护人被后端拒绝注销后账号必须保留");

        JsonNode caredPreflight = body(mvc.perform(get("/api/v1/me/account-closure")
                .header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canCloseAccount").value(false))
            .andExpect(jsonPath("$.activeRelationCount").value(1))
            .andReturn());
        assertEquals("CARED", caredPreflight.at("/activeRelations/0/myRole").asText());
        assertEquals(caregiver.getId(), caredPreflight.at("/activeRelations/0/contactUserId").asText());

        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ACCOUNT_HAS_ACTIVE_CARE_RELATIONS"));
        assertTrue(userExists(cared.getId()), "被照护人被后端拒绝注销后账号必须保留");
    }

    @Test void caredOwnerCanUnilaterallyEndAllRelationsThenRegainOwnControlAndClose() throws Exception {
        User caregiver1 = user("照护人甲");
        User caregiver2 = user("照护人乙");
        User cared = user("被照护人");
        String profile1 = profile(cared, "档案一", "老人");
        String profile2 = profile(cared, "档案二", "老人");
        String relation1 = relation(caregiver1, cared, profile1);
        String relation2 = relation(caregiver2, cared, profile2);
        String plan1 = plan(cared, profile1);
        String task1 = task(plan1, LocalDateTime.now().plusDays(1).withHour(9).withMinute(0), "PENDING");

        mvc.perform(put("/api/v1/medication-profiles/" + profile1).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"受限名称\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));

        // 计划执行期间双方均不得解除照护关系，须先停止该档案的执行中计划
        mvc.perform(delete("/api/v1/family/relations/" + relation1).header("Authorization", token(cared)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PLAN_IN_EXECUTION"));

        mvc.perform(post("/api/v1/reminders/plans/" + plan1 + "/pause").header("Authorization", token(cared)))
            .andExpect(status().isOk());

        // 被照护人不需要照护人同意，单方解除第一段关系
        mvc.perform(delete("/api/v1/family/relations/" + relation1).header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("REVOKED"));
        assertEquals("REVOKED", relationStatus(relation1));
        assertEquals(0, activeAuthCount(relation1), "解除后旧授权必须立即失效");
        assertEquals(0, activeGrantCount(relation1), "解除后新表授权必须立即失效");

        // 第一份档案权限恢复；第二份仍处于另一段照护关系中，继续保持受限
        mvc.perform(put("/api/v1/medication-profiles/" + profile1).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"恢复后的名称\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("恢复后的名称"));
        mvc.perform(put("/api/v1/medication-profiles/" + profile2).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"仍应受限\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));

        // 已解除关系的照护人不能再操作原档案
        mvc.perform(put("/api/v1/medication-profiles/" + profile1).header("Authorization", token(caregiver1))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"旧页面请求\"}"))
            .andExpect(status().is4xxClientError());
        assertEquals("恢复后的名称", jdbc.queryForObject(
            "SELECT display_name FROM medication_profiles WHERE id=?", String.class, profile1));

        // 还剩一段关系：仍不能注销
        mvc.perform(get("/api/v1/me/account-closure").header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canCloseAccount").value(false))
            .andExpect(jsonPath("$.activeRelationCount").value(1));
        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ACCOUNT_HAS_ACTIVE_CARE_RELATIONS"));

        // 解除最后一段后，档案/计划/待服任务完整保留，本人恢复权限并可正常注销
        mvc.perform(delete("/api/v1/family/relations/" + relation2).header("Authorization", token(cared)))
            .andExpect(status().isOk());
        assertEquals(1, count("SELECT COUNT(*) FROM medication_profiles WHERE id=?", profile1));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_plans WHERE id=?", plan1));
        assertEquals(1, count("SELECT COUNT(*) FROM reminder_tasks WHERE id=?", task1));
        mvc.perform(put("/api/v1/medication-profiles/" + profile2).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"全部解除后恢复\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("全部解除后恢复"));
        mvc.perform(get("/api/v1/me/account-closure").header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canCloseAccount").value(true))
            .andExpect(jsonPath("$.activeRelationCount").value(0));
        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isNoContent());
        assertFalse(userExists(cared.getId()));
    }

    /* ----------------------- 二、照护关系生效后的修改权限 ----------------------- */

    @Test void caregiverCannotSelfGrantAndPermissionsAreIndependentAndRevocable() throws Exception {
        User caregiver = user("照护人");
        User cared = user("被照护人");
        String profile = profile(cared, "主要档案", "老人");
        String relationId = relation(caregiver, cared, profile);
        String planId = plan(cared, profile);

        // 照护人不能给自己授权（新旧权限码都不行）
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(caregiver)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("SELF_GRANT_FORBIDDEN"));
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_OWN_REMINDER")
                .param("enabled", "true").header("Authorization", token(caregiver)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("SELF_GRANT_FORBIDDEN"));
        assertEquals(0, activeGrantCount(relationId));

        // 未授权时照护人不能改周期、换药或改档案资料
        String originalRule = scheduleRule(planId);
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":7,\"intervalDays\":1}"))
            .andExpect(status().is4xxClientError());
        assertEquals(originalRule, scheduleRule(planId));

        // 档案本人只授予「服药时间与周期」一项
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":7,\"intervalDays\":1}"))
            .andExpect(status().isOk());
        assertTrue(scheduleRule(planId).contains("\"durationDays\":7"));
        // 同一授权不能扩大为「药品与剂量」权限
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/medicine").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("medicineId", medicine2))))
            .andExpect(status().is4xxClientError());
        assertEquals(medicine, jdbc.queryForObject("SELECT medicine_id FROM medication_plans WHERE id=?", String.class, planId));

        // 撤权后旧页面再次提交周期修改必须立即被拦截
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "false").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":10,\"intervalDays\":1}"))
            .andExpect(status().is4xxClientError());
        assertTrue(scheduleRule(planId).contains("\"durationDays\":7"));

        // 档案资料与紧急联系人权限相互独立
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PROFILE_INFO")
                .param("enabled", "true").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/medication-profiles/" + profile).header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"照护人改名\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("照护人改名"));
        mvc.perform(put("/api/v1/medication-profiles/" + profile).header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"emergencyContactName\":\"紧急联系人\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        assertTrue(jdbc.queryForObject("SELECT emergency_contact_name FROM medication_profiles WHERE id=?",
            String.class, profile) == null);

        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/EDIT_PROFILE_INFO")
                .param("enabled", "false").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/medication-profiles/" + profile).header("Authorization", token(caregiver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"撤权后旧请求\"}"))
            .andExpect(status().isForbidden());
        assertEquals("照护人改名", jdbc.queryForObject(
            "SELECT display_name FROM medication_profiles WHERE id=?", String.class, profile));

        // 档案内药品资料单独授权、撤销
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/MANAGE_PROFILE_MEDICINES")
                .param("enabled", "true").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/medication-profiles/" + profile + "/medicines")
                .header("Authorization", token(caregiver)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"授权后新增药品\",\"spec\":\"10片\"}"))
            .andExpect(status().isCreated());
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/plan-permissions/MANAGE_PROFILE_MEDICINES")
                .param("enabled", "false").header("Authorization", token(cared)))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/medication-profiles/" + profile + "/medicines")
                .header("Authorization", token(caregiver)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"撤权后新增药品\"}"))
            .andExpect(status().is4xxClientError());
        assertEquals(1, count("SELECT COUNT(*) FROM profile_medicines WHERE profile_id=?", profile));
    }

    @Test void allActiveCaregiversMustAllowTheSameField() throws Exception {
        var owner = user("本人");
        var first = user("照护甲");
        var second = user("照护乙");
        String id = profile(owner, "合成档案", "本人");
        String a = relation(first, owner, id);
        String b = relation(second, owner, id);
        for (int step=0; step<3; step++) {
            String key = step==0 ? a : b;
            mvc.perform(put("/api/v1/family/relations/"+key+"/self-edit-permissions/EDIT_PROFILE_INFO")
                    .param("enabled",String.valueOf(step<2)).header("Authorization",token(step==0 ? first : second)))
                .andExpect(status().isOk());
            mvc.perform(put("/api/v1/medication-profiles/"+id).header("Authorization",token(owner))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("displayName","修改"+step))))
                .andExpect(step==1 ? status().isOk() : status().isForbidden());
        }
    }

    @Test void ownerExceptionIsGrantedByCaregiverPerFieldAndOnlyAffectsRelevantProfile() throws Exception {
        User caregiver = user("照护人");
        User cared = user("被照护人");
        String managedProfile = profile(cared, "受照护档案", "老人");
        String personalProfile = profile(cared, "未受照护档案", "老人");
        String medId = createProfileMedicine(cared, managedProfile, "本人建档药品");
        String relationId = relation(caregiver, cared, managedProfile);
        String planId = plan(cared, managedProfile);

        // 默认受限；同一账号下不受照护关系约束的档案仍可正常修改
        mvc.perform(put("/api/v1/medication-profiles/" + managedProfile).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"受限名称\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        mvc.perform(put("/api/v1/medication-profiles/" + personalProfile).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"其他档案可改\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("其他档案可改"));

        JsonNode listed = body(mvc.perform(get("/api/v1/medication-profiles").header("Authorization", token(cared)))
            .andExpect(status().isOk()).andReturn());
        JsonNode managed = null;
        for (JsonNode item : listed) if (managedProfile.equals(item.get("id").asText())) managed = item;
        assertNotNull(managed);
        assertTrue(managed.get("careManaged").asBoolean());
        assertTrue(managed.get("careRestricted").asBoolean());
        assertTrue(managed.get("careNotice").asText().contains("照护管理"));
        assertTrue(managed.get("caregiverNames").toString().contains("照护人"));
        assertTrue(managed.get("editableFields").isEmpty());

        // 被照护人不能给自己授权，只有照护人能设置例外授权
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PROFILE_INFO")
                .param("enabled", "true").header("Authorization", token(cared)))
            .andExpect(status().is4xxClientError());

        // 照护人只开放「档案资料」一项
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PROFILE_INFO")
                .param("enabled", "true").header("Authorization", token(caregiver)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.selfEditPermissions").value(org.hamcrest.Matchers.hasItem("EDIT_PROFILE_INFO")));
        mvc.perform(put("/api/v1/medication-profiles/" + managedProfile).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"例外授权后改名\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("例外授权后改名"));
        // 例外授权不会自动扩大到紧急联系人
        mvc.perform(put("/api/v1/medication-profiles/" + managedProfile).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"emergencyContactName\":\"越权联系人\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        assertTrue(jdbc.queryForObject("SELECT emergency_contact_name FROM medication_profiles WHERE id=?",
            String.class, managedProfile) == null);
        // 也不会扩大到计划周期、药品或档案药品
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":9,\"intervalDays\":1}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        mvc.perform(put("/api/v1/medication-profiles/" + managedProfile + "/medicines/" + medId)
                .header("Authorization", token(cared)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"spec\":\"越权修改规格\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));

        // 照护人再逐项开放周期；撤掉档案资料例外后立即恢复受限
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PLAN_SCHEDULE")
                .param("enabled", "true").header("Authorization", token(caregiver)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":9,\"intervalDays\":1}"))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/family/relations/" + relationId + "/self-edit-permissions/EDIT_PROFILE_INFO")
                .param("enabled", "false").header("Authorization", token(caregiver)))
            .andExpect(status().isOk());
        mvc.perform(put("/api/v1/medication-profiles/" + managedProfile).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"撤权后旧页面\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));

        // 被照护人保留本人账号安全设置控制权
        mvc.perform(post("/api/v1/me/password").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123",
                    "newPassword", "NewPassword456"))))
            .andExpect(status().isNoContent());
    }

    /* ------------------------ 三、保留日常服药操作与紧急停止 ------------------------ */

    @Test void dailyDoseActionsAndEmergencyStopRemainAvailableWhenCaredOwnerIsRestricted() throws Exception {
        User caregiver = user("照护人");
        User cared = user("被照护人");
        String profile = profile(cared, "受照护档案", "老人");
        relation(caregiver, cared, profile);
        String planId = plan(cared, profile);
        String ruleBefore = scheduleRule(planId);
        String dosageBefore = jdbc.queryForObject("SELECT dosage_text FROM medication_plans WHERE id=?", String.class, planId);

        String dueTask = task(planId, LocalDateTime.now().minusMinutes(5), "PENDING");
        String postponeTask = task(planId, LocalDateTime.now().minusMinutes(1), "PENDING");
        String futureTask = task(planId, LocalDateTime.now().plusDays(1).withHour(9).withMinute(0), "PENDING");

        // 结构修改仍被拦截
        mvc.perform(put("/api/v1/reminders/plans/" + planId + "/cycle").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationDays\":12,\"intervalDays\":1}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));
        mvc.perform(put("/api/v1/reminders/" + futureTask).header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"time\":\"10:30\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CARE_MANAGEMENT_RESTRICTED"));

        // 确认已服药
        mvc.perform(post("/api/v1/reminders/" + dueTask + "/actions").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"TAKEN\",\"actualQuantity\":1,\"actualUnit\":\"片\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.task.status").value("COMPLETED"));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", dueTask));

        // 纠错（撤销误记）后再次补记
        mvc.perform(put("/api/v1/reminders/" + dueTask + "/intake").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"undo\":true}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/v1/reminders/" + dueTask + "/actions").header("Authorization", token(cared))
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"TAKEN\",\"note\":\"补记服药\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.task.status").value("COMPLETED"));

        // 延后本次提醒：只生成新的本次提醒任务，不改原计划的预设时间与周期
        JsonNode postponed = body(mvc.perform(post("/api/v1/reminders/" + postponeTask + "/actions")
                .header("Authorization", token(cared)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"POSTPONED\",\"postponeMinutes\":15}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.newTask").exists())
            .andReturn());
        assertNotNull(postponed.at("/newTask/id").asText());
        assertEquals(ruleBefore, scheduleRule(planId), "延后只改本次提醒，不得修改计划预设时间/周期");
        assertEquals(dosageBefore, jdbc.queryForObject(
            "SELECT dosage_text FROM medication_plans WHERE id=?", String.class, planId));

        // 紧急停止入口在受照护管理时仍然可用，且提示语明确停止提醒不代表停止用药
        mvc.perform(get("/api/v1/reminders/plan-history/" + planId).header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canStop").value(true))
            .andExpect(jsonPath("$.canManage").value(false));
        JsonNode stopped = body(mvc.perform(post("/api/v1/reminders/plans/" + planId + "/stop-reminder")
                .param("profileId", profile).header("Authorization", token(cared)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reminderEnabled").value(false))
            .andReturn());
        assertTrue(stopped.get("message").asText().contains("停止提醒不代表停止用药"));
        assertEquals(0, jdbc.queryForObject(
            "SELECT reminder_enabled FROM medication_plans WHERE id=?", Integer.class, planId));
        assertEquals("ACTIVE", jdbc.queryForObject(
            "SELECT status FROM medication_plans WHERE id=?", String.class, planId));
        assertEquals(ruleBefore, scheduleRule(planId), "停止提醒不得改动计划预设时间/周期");
        assertEquals(dosageBefore, jdbc.queryForObject(
            "SELECT dosage_text FROM medication_plans WHERE id=?", String.class, planId), "停止提醒不得改动剂量");
        assertEquals("CANCELLED", jdbc.queryForObject(
            "SELECT status FROM reminder_tasks WHERE id=?", String.class, futureTask));
        assertEquals("COMPLETED", jdbc.queryForObject(
            "SELECT status FROM reminder_tasks WHERE id=?", String.class, dueTask));
        assertTrue(count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", dueTask) >= 1,
            "停止提醒不得删除已有服药记录");
    }

    /* -------------------- 四、原创建人注销与历史清理保护 -------------------- */

    @Test void originalCreatorClosureKeepsHandedOverProfilePlanAndHistory() throws Exception {
        User creator = user("原创建人");
        User recipient = user("接收人");
        String handedProfile = profileWithCreator(recipient, creator, "已交接档案", "老人");
        String profileMedicine = createProfileMedicine(recipient, handedProfile, "交接档案药品");
        jdbc.update("UPDATE profile_medicines SET created_by=? WHERE id=?", creator.getId(), profileMedicine);
        String planId = plan(creator, handedProfile);
        String completedTask = task(planId, LocalDateTime.now().minusDays(1), "COMPLETED");
        String pendingTask = task(planId, LocalDateTime.now().plusDays(1), "PENDING");
        String recordId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medication_records(id,actor_id,reminder_task_id,action,actual_at) VALUES(?,?,?,?,?)",
            recordId, creator.getId(), completedTask, "TAKEN", LocalDateTime.now().minusDays(1));

        // 交接时建立的有效照护关系会拦住原创建人注销
        String relationId = relation(creator, recipient, handedProfile);
        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(creator))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ACCOUNT_HAS_ACTIVE_CARE_RELATIONS"));

        // 计划执行期间双方均不得解除照护关系（先停计划再解除）
        mvc.perform(delete("/api/v1/family/relations/" + relationId).header("Authorization", token(recipient)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PLAN_IN_EXECUTION"));

        // 档案本人暂停计划后，接收人单方解除，原创建人可注销
        mvc.perform(post("/api/v1/reminders/plans/" + planId + "/pause").header("Authorization", token(recipient)))
            .andExpect(status().isOk());
        mvc.perform(delete("/api/v1/family/relations/" + relationId).header("Authorization", token(recipient)))
            .andExpect(status().isOk());
        mvc.perform(get("/api/v1/me/account-closure").header("Authorization", token(creator)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canCloseAccount").value(true));
        mvc.perform(post("/api/v1/me/close-account").header("Authorization", token(creator))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "TestPassword123"))))
            .andExpect(status().isNoContent());
        assertFalse(userExists(creator.getId()));

        // 已交接档案、档案药品、计划、任务与服药历史必须完整保留
        assertEquals(1, count("SELECT COUNT(*) FROM medication_profiles WHERE id=? AND owner_user_id=?",
            handedProfile, recipient.getId()));
        assertEquals(1, count("SELECT COUNT(*) FROM profile_medicines WHERE id=? AND profile_id=?", profileMedicine, handedProfile));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_plans WHERE id=? AND profile_id=?", planId, handedProfile));
        assertEquals(1, count("SELECT COUNT(*) FROM reminder_tasks WHERE id=?", completedTask));
        assertEquals(1, count("SELECT COUNT(*) FROM reminder_tasks WHERE id=?", pendingTask));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE id=?", recordId));
        assertEquals(SystemActor.USER_ID, jdbc.queryForObject(
            "SELECT actor_id FROM medication_records WHERE id=?", String.class, recordId));
        assertEquals(SystemActor.USER_ID, jdbc.queryForObject(
            "SELECT created_by FROM medication_plans WHERE id=?", String.class, planId));
        assertEquals(SystemActor.USER_ID, jdbc.queryForObject(
            "SELECT created_by FROM medication_profiles WHERE id=?", String.class, handedProfile));
        assertEquals(SystemActor.USER_ID, jdbc.queryForObject(
            "SELECT created_by FROM profile_medicines WHERE id=?", String.class, profileMedicine));
    }

    @Test void closedAccountCleanupSkipsLegacyAccountWithActiveRelationAndProtectsHandedData() throws Exception {
        User legacy = user("历史注销账号");
        User cared = user("被照护人");
        String profile = profileWithCreator(cared, legacy, "历史交接档案", "老人");
        String relationId = relation(legacy, cared, profile);
        // 模拟旧版注销留下的 DISABLED + closed_at 残留账号，但仍有有效照护关系
        jdbc.update("UPDATE users SET status='DISABLED', closed_at=CURRENT_TIMESTAMP WHERE id=?", legacy.getId());

        cleanup.run(null);
        assertTrue(userExists(legacy.getId()), "历史注销清理遇到有效照护关系必须跳过，不能误删账号");
        assertEquals(1, count("SELECT COUNT(*) FROM medication_profiles WHERE id=?", profile));
        assertEquals("ACTIVE", relationStatus(relationId));

        // 双方解除关系后再次清理：残留账号可被清理，但已交接档案不随原创建人删除
        mvc.perform(delete("/api/v1/family/relations/" + relationId).header("Authorization", token(cared)))
            .andExpect(status().isOk());
        cleanup.run(null);
        assertFalse(userExists(legacy.getId()), "解除照护关系后历史注销账号可按规则清理");
        assertEquals(1, count("SELECT COUNT(*) FROM medication_profiles WHERE id=? AND owner_user_id=?",
            profile, cared.getId()));
        assertEquals(SystemActor.USER_ID, jdbc.queryForObject(
            "SELECT created_by FROM medication_profiles WHERE id=?", String.class, profile));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=?", cared.getId()));
    }

    /* ------------------------------- 工具 ------------------------------- */

    @Test void familyTasksStaySeparateAcrossFiveProfiles() throws Exception {
        User me = user("刘开放"), mother = user("张翠兰"), sister = user("刘小珍");
        String self = profile(me,"本人","刘开放"), father = profile(me,"家人","刘建国"),
            child = profile(me,"家人","刘子豪"), a = profile(mother,"张翠兰","张翠兰"),
            b = profile(sister,"刘小珍","刘小珍");
        jdbc.update("UPDATE medication_profiles SET owner_user_id=NULL,profile_type='DEPENDENT' WHERE id IN (?,?)",father,child);
        String relation = relation(me,mother,a);
        relation(me,sister,b);
        var ids = List.of(self,father,child,a,b);
        int[] ages = {31,65,7,62,30};
        for(int i=0;i<ids.size();i++) jdbc.update("UPDATE medication_profiles SET birth_date=? WHERE id=?",
            LocalDate.now().minusYears(ages[i]),ids.get(i));
        var due = LocalDate.now().atStartOfDay();
        var plans = ids.stream().map(id -> plan(me,id)).toList();
        var tasks = plans.stream().map(id -> task(id,due,"PENDING")).toList();
        String path = "/api/v1/reminders/";
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", token(me)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(5))
            .andExpect(jsonPath("$[0].canViewReminders").value(true));
        mvc.perform(get(path+"plan-history/"+plans.get(1)).header("Authorization",token(me)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.profileName").value("家人"))
            .andExpect(jsonPath("$.profileId").value(father));
        for (int repeat=0; repeat<2; repeat++) {
            var rows = body(mvc.perform(get(path+"family").header("Authorization",token(me)))
                .andExpect(status().isOk()).andReturn());
            assertEquals(5,rows.size());
            var seen = new java.util.HashSet<String>();
            for (var row : rows) {
                int i = tasks.indexOf(row.get("id").asText());
                assertTrue(seen.add(ids.get(i)));
                assertEquals(ids.get(i), row.get("profileId").asText());
                assertEquals(plans.get(i), row.get("planId").asText());
                assertEquals(i<3, row.get("canRecord").asBoolean());
            }
        }
        String tomorrow = LocalDate.now().plusDays(1).toString();
        task(plans.get(0),due.plusDays(1),"PENDING");
        mvc.perform(get(path+"family").param("through",LocalDate.now().toString()).header("Authorization",token(me)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(5));
        mvc.perform(get(path+"family").param("profileId",self).param("from",tomorrow).header("Authorization",token(me)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].profileId").value(self));
        mvc.perform(get(path+"family").param("profileId",self).header("Authorization",token(admin)))
            .andExpect(status().is4xxClientError());
        mvc.perform(get(path+"family").header("Authorization",token(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        for(int attempt=0;attempt<3;attempt++) {
            int i = attempt==0 ? 3 : 1;
            var action = mvc.perform(post(path+tasks.get(i)+"/actions").header("Authorization",token(me))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                    Map.of("action","TAKEN","actualQuantity",1,"actualUnit","片"))));
            if(attempt==1) action.andExpect(status().isOk());
            else action.andExpect(status().is4xxClientError());
        }
        for(int i=0;i<5;i++) {
            assertEquals(i==1?29:30,jdbc.queryForObject("SELECT remaining_quantity FROM medication_plans WHERE id=?",Integer.class,plans.get(i)));
            assertEquals(i==1?1:0,count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?",tasks.get(i)));
        }
        mvc.perform(put(path+tasks.get(1)+"/intake").header("Authorization",token(me))
            .contentType(MediaType.APPLICATION_JSON).content("{\"undo\":true}")).andExpect(status().isOk());
        jdbc.update("UPDATE reminder_tasks SET status='MISSED' WHERE id=?",tasks.get(2));
        mvc.perform(post(path+tasks.get(2)+"/actions").header("Authorization",token(me))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                Map.of("action","TAKEN","actualQuantity",1,"actualUnit","片")))).andExpect(status().isOk());
        for (int i=0;i<5;i++) {
            assertEquals(i==2?29:30,jdbc.queryForObject("SELECT remaining_quantity FROM medication_plans WHERE id=?",Integer.class,plans.get(i)));
            assertEquals(i==2?1:0,count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=? AND voided_at IS NULL",tasks.get(i)));
            mvc.perform(get("/api/v1/reminders").param("profileId",ids.get(i)).header("Authorization",token(me)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(i==0?2:1))
                .andExpect(jsonPath("$[0].id").value(tasks.get(i)));
        }
        mvc.perform(post(path+"plans/"+plans.get(1)+"/pause").param("profileId",child)
            .header("Authorization",token(me))).andExpect(status().is4xxClientError());
        mvc.perform(post(path+"plans/"+plans.get(1)+"/pause").param("profileId",father)
            .header("Authorization",token(me))).andExpect(status().isOk());
        for(int i=0;i<5;i++) assertEquals(i==1?1:0,
            count("SELECT COUNT(*) FROM medication_plans WHERE paused_at IS NOT NULL AND id=?",plans.get(i)));
        for (String id : ids) {
            mvc.perform(get(path+"plan-history").param("profileId",id).param("status","PLANS")
                    .header("Authorization",token(me)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.statusCounts.PAUSED").value(id.equals(father)?1:0))
                .andExpect(jsonPath("$.statusCounts.ACTIVE").value(id.equals(father)?0:1));
        }
        jdbc.update("UPDATE family_relations SET status='REVOKED' WHERE id=?",relation);
        mvc.perform(get(path+"family").header("Authorization",token(me)))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.profileId == '"+a+"')]").isEmpty());
        mvc.perform(get(path+tasks.get(3)).header("Authorization",token(me))).andExpect(status().is4xxClientError());
    }

    private User user(String displayName) {
        String id = UUID.randomUUID().toString();
        String username = "t_" + id.substring(0, 8);
        User u = MemberFixture.adult(new User(id, username, encoder.encode("TestPassword123"), displayName));
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private String medicine(String name) {
        String category = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version,created_by) VALUES(?,'OTC','ACTIVE',1,?)",
            category, admin.getId());
        jdbc.update("""
            INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by)
            VALUES(?,?,?,?,1,'PUBLISHED',?)
            """, id, name + id.substring(0, 4), name + id.substring(0, 4), category, admin.getId());
        return id;
    }

    private String profile(User owner, String displayName, String personName) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,
                                            display_name,person_name,status)
            VALUES(?,?,?,?,'SELF',?,?,'ACTIVE')
            """, id, owner.getId(), owner.getId(), owner.getId(), displayName, personName);
        return id;
    }

    private String profileWithCreator(User owner, User creator, String displayName, String personName) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,
                                            display_name,person_name,status)
            VALUES(?,?,?,?,'SELF',?,?,'ACTIVE')
            """, id, owner.getId(), owner.getId(), creator.getId(), displayName, personName);
        return id;
    }

    private String relation(User caregiver, User cared, String profileId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetUsername", cared.getUsername());
        payload.put("relationType", "CHILD");
        payload.put("note", "照护关系测试");
        String requestId = body(mvc.perform(post("/api/v1/family/care-requests")
                .header("Authorization", token(caregiver)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isOk()).andReturn()).get("id").asText();
        mvc.perform(post("/api/v1/family/care-requests/" + requestId + "/approve")
                .header("Authorization", token(cared)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("profileId", profileId, "allowPlanCreation", false))))
            .andExpect(status().isOk());
        return jdbc.queryForObject("""
            SELECT id FROM family_relations
             WHERE profile_id=? AND related_user_id=? AND status='ACTIVE'
             ORDER BY confirmed_at DESC, id DESC LIMIT 1
            """, String.class, profileId, caregiver.getId());
    }

    private String plan(User creator, String profileId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,source_type,start_date,end_date,
                schedule_rule,dosage_text,remaining_quantity,quantity_unit)
            VALUES(?,?,?,?,'ACTIVE','SELF_OTC',?,?,'{"times":["09:00"],"intervalDays":1,"durationDays":5}',?,30,'片')
            """, id, profileId, medicine, creator.getId(), LocalDate.now(), LocalDate.now().plusDays(4),
            crypto.encrypt("每次1片"));
        return id;
    }

    private String task(String planId, LocalDateTime scheduledAt, String status) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,?)",
            id, planId, scheduledAt, status);
        return id;
    }

    private String createProfileMedicine(User actor, String profileId, String displayName) throws Exception {
        return body(mvc.perform(post("/api/v1/medication-profiles/" + profileId + "/medicines")
                .header("Authorization", token(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("displayName", displayName, "spec", "10片",
                    "intendedPopulation","合成人群","usageNote","包装摘录"))))
            .andExpect(status().isCreated())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.usageNote").value("包装摘录"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.intendedPopulation").value("合成人群")).andReturn()).get("id").asText();
    }

    @Test
    void logoutRevokesOnlyThePresentedLogin() throws Exception {
        User u=user("合成会话");
        String first=token(u), second=token(u);
        mvc.perform(post("/api/v1/auth/logout").header("Authorization",first)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization",first)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me").header("Authorization",second)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/logout").header("Authorization",first)).andExpect(status().isNoContent());
    }

    private String token(User user) { return "Bearer " + jwt.create(user); }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private boolean userExists(String id) {
        return count("SELECT COUNT(*) FROM users WHERE id=?", id) > 0;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String relationStatus(String relationId) {
        return jdbc.queryForObject("SELECT status FROM family_relations WHERE id=?", String.class, relationId);
    }

    private int activeAuthCount(String relationId) {
        return count("SELECT COUNT(*) FROM care_authorizations WHERE family_relation_id=? AND revoked_at IS NULL", relationId);
    }

    private int activeGrantCount(String relationId) {
        return count("SELECT COUNT(*) FROM care_permission_grants WHERE family_relation_id=? AND revoked_at IS NULL", relationId);
    }

    private String scheduleRule(String planId) {
        return jdbc.queryForObject("SELECT schedule_rule FROM medication_plans WHERE id=?", String.class, planId);
    }
}