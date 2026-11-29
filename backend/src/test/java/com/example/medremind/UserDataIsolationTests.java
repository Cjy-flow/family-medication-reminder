package com.example.medremind;

import com.example.medremind.ai.AiAuthorizedContextRepository;
import com.example.medremind.ai.AiProvider;
import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.MedicationProfileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:isolation;MODE=MySQL",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class UserDataIsolationTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired MedicationProfileService profiles;
    @Autowired AiAuthorizedContextRepository contexts;
    @MockitoBean AiProvider provider;
    @MockitoBean ReminderRepository reminders;
    User a, b;
    String pa, pb, conversation, relation;

    @BeforeEach void prepare() {
        Role role = roles.findById("USER").orElseGet(() -> roles.save(new Role("USER", "用户")));
        a = new User(UUID.randomUUID().toString(), "a_" + System.nanoTime(), "hash", "A");
        b = new User(UUID.randomUUID().toString(), "b_" + System.nanoTime(), "hash", "B");
        a.addRole(role); b.addRole(role); users.save(a); users.save(b);
        pa = UUID.randomUUID().toString(); pb = UUID.randomUUID().toString();
        for (var entry : Map.of(pa, a, pb, b).entrySet()) {
            jdbc.update("INSERT INTO medication_profiles (id,owner_user_id,profile_type,display_name,status,birth_date) VALUES (?,?,'SELF',?,'ACTIVE','1990-01-01')",
                entry.getKey(), entry.getValue().getId(), entry.getValue().getDisplayName());
        }
        conversation = UUID.randomUUID().toString(); relation = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_conversations (id,requester_id,profile_id,status) VALUES (?,?,?,'ACTIVE')", conversation, a.getId(), pa);
        jdbc.update("INSERT INTO ai_messages (id,conversation_id,role,content) VALUES (?,?,'USER','A_PRIVATE_CHAT')", UUID.randomUUID().toString(), conversation);
    }

    private String bearer(User user) { return "Bearer " + jwt.create(user); }
    private void grant(String code, boolean expired) {
        jdbc.update("INSERT INTO care_authorizations (id,family_relation_id,permission_code,expires_at) VALUES (?,?,?,?)",
            UUID.randomUUID().toString(), relation, code,
            expired ? java.sql.Timestamp.valueOf("2000-01-01 00:00:00") : null);
    }
    private void relate() {
        jdbc.update("INSERT INTO family_relations (id,profile_id,related_user_id,status) VALUES (?,?,?,'ACTIVE')", relation, pa, b.getId());
    }

    @Test void conversationsArePrivateEvenWhenProfileIsShared() throws Exception {
        relate(); grant("VIEW_PROFILE", false); grant("VIEW_REMINDERS", false);
        mvc.perform(get("/api/v1/ai/conversations").header("Authorization", bearer(b)))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get("/api/v1/ai/conversations/" + conversation).header("Authorization", bearer(b)))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/ai/conversations/" + conversation).header("Authorization", bearer(a)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.messages[0].content").value("A_PRIVATE_CHAT"));
        for (User caller : new User[]{a, b}) {
            mvc.perform(post("/api/v1/ai/ask").header("Authorization", bearer(caller))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                    "question", "今天需要吃什么药", "profileId", pb, "conversationId", conversation))))
                .andExpect(status().isConflict());
        }
        mvc.perform(post("/api/v1/ai/suggestions/foreign-message/apply").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isNotFound());
        verifyNoInteractions(provider);
    }

    @Test void otherAccountsCannotReadProfilesRemindersRecordsOrCalendar() throws Exception {
        assertThat(profiles.list(b)).extracting(p -> p.id()).containsExactly(pb);
        for (String path : new String[]{"/api/v1/reminders?profileId=" + pa,
            "/api/v1/medication-records?profileId=" + pa,
            "/api/v1/reminders/calendar?profileId=" + pa + "&month=2026-10"}) {
            mvc.perform(get(path).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        }
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        mvc.perform(post("/api/v1/ai/ask").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                "question", "PRIVATE_QUESTION_WITHOUT_ACCESS", "profileId", pa))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.refusalReason").value("NOT_AUTHORIZED"));
        assertThat(jdbc.queryForList("SELECT summary FROM audit_logs WHERE actor_id=?", String.class, b.getId()))
            .allMatch(summary -> !summary.contains("PRIVATE_QUESTION_WITHOUT_ACCESS"));
        verify(provider, never()).complete(anyString(), anyString());
    }

    @Test void familyRelationshipDoesNotGrantImplicitOrExpiredPermissions() {
        relate();
        assertThat(profiles.list(b)).extracting(p -> p.id()).doesNotContain(pa);
        grant("VIEW_PROFILE", false);
        assertThat(profiles.hasPermission(b, pa, "VIEW_PROFILE")).isTrue();
        assertThat(profiles.hasPermission(b, pa, "VIEW_REMINDERS")).isFalse();
        assertThat(profiles.hasPermission(b, pa, "CONFIRM_MEDICATION")).isFalse();
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        grant("VIEW_REMINDERS", true);
        assertThat(profiles.hasPermission(b, pa, "VIEW_REMINDERS")).isFalse();
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        jdbc.update("UPDATE care_authorizations SET revoked_at=CURRENT_TIMESTAMP WHERE family_relation_id=?", relation);
        assertThat(profiles.list(b)).extracting(p -> p.id()).doesNotContain(pa);
    }

    @Test void adminRoleDoesNotExposeAllMedicalProfiles() {
        Role admin = roles.findById("ADMIN").orElseGet(() -> roles.save(new Role("ADMIN", "管理员")));
        b.addRole(admin); users.save(b);
        assertThat(profiles.list(b)).extracting(p -> p.id()).containsExactly(pb);
    }

    @Test void readOnlyFamilyCannotRecordMedicationOrEditOthersPlans() throws Exception {
        relate(); grant("VIEW_PROFILE", false); grant("VIEW_REMINDERS", false);
        var task = mock(ReminderRepository.TaskRow.class);
        when(task.profileId()).thenReturn(pa);
        when(reminders.findTaskById("private-task")).thenReturn(task);
        mvc.perform(post("/api/v1/reminders/private-task/actions").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"TAKEN\"}"))
            .andExpect(status().isNotFound());
        when(reminders.findPlan("private-plan")).thenReturn(new ReminderRepository.PlanRef(
            "private-plan", pa, "medicine", "药品", "SELF_OTC", null, a.getId(), null));
        mvc.perform(delete("/api/v1/reminders/plans/private-plan").header("Authorization", bearer(b)))
            .andExpect(status().isNotFound());
        verify(reminders, never()).softDeletePlan(anyString());
        assertThat(profiles.list(b).stream().filter(p -> p.id().equals(pa)).findFirst().orElseThrow().birthDate()).isNotNull();
        jdbc.update("DELETE FROM care_authorizations WHERE family_relation_id=? AND permission_code='VIEW_PROFILE'", relation);
        assertThat(profiles.list(b).stream().filter(p -> p.id().equals(pa)).findFirst().orElseThrow().birthDate()).isNull();
    }

    @Test void avatarsArePrivateAndCannotBeClaimedByAnotherAccount() throws Exception {
        String path = "/api/v1/avatars/00000000-0000-0000-0000-000000000001.png";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/me/profile").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                "username", b.getUsername(), "displayName", "B", "avatar", path))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_AVATAR"));
    }

    @Test void expiredDoctorRelationshipDoesNotGrantMedicalAccess() {
        String doctorId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO doctor_profiles (id,user_id,status) VALUES (?,?,'APPROVED')", doctorId, b.getId());
        jdbc.update("INSERT INTO patient_doctor_relations (id,doctor_id,profile_id,status,end_at) VALUES (?,?,?,'ACTIVE','2000-01-01')",
            UUID.randomUUID().toString(), doctorId, pa);
        assertThat(profiles.hasPermission(b, pa, "VIEW_REMINDERS")).isFalse();
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
    }
}
