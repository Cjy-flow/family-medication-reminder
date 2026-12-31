package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 档案更新的字段语义：null = 本次不改这一项，空串 = 清空这一项。
 *
 * 这条契约容易被前端误用——把空输入框序列化成 null 会让"清空病史"变成静默失败：
 * 后端判定没有变化、返回 changed=false，界面提示"内容没有变化"，但用户以为存了。
 * 前后端都改过一次，这里用测试把语义固定下来，避免以后又被"顺手简化"掉。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:profileupdate;MODE=MySQL",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class ProfileUpdateTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired JwtService jwt;

    User owner;
    String profileId;

    @BeforeEach void prepare() {
        Role role = roles.findById("USER").orElseGet(() -> roles.save(new Role("USER", "用户")));
        owner = MemberFixture.adult(new User(UUID.randomUUID().toString(), "u_" + System.nanoTime(), "hash", "本人"));
        owner.addRole(role);
        users.save(owner);
        profileId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles
              (id, owner_user_id, created_by, profile_type, display_name, birth_date,
               medical_history, allergy_history, status)
            VALUES (?,?,?,'SELF','张三','1990-01-01','高血压 10 年','青霉素过敏','ACTIVE')
            """, profileId, owner.getId(), owner.getId());
    }

    private String bearer() { return "Bearer " + jwt.create(owner); }

    private String stored(String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM medication_profiles WHERE id = ?",
            String.class, profileId);
    }

    @Test void blankStringClearsField() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"medicalHistory":"","allergyHistory":"   "}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.changed").value(true))
            .andExpect(jsonPath("$.medicalHistory").value(nullValue()))
            .andExpect(jsonPath("$.allergyHistory").value(nullValue()));

        assertThat(stored("medical_history")).isNull();
        assertThat(stored("allergy_history")).isNull();
    }

    @Test void nullMeansLeaveUnchanged() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"medicalHistory":null,"allergyHistory":null,"displayName":"张三"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.changed").value(false));

        assertThat(stored("medical_history")).isEqualTo("高血压 10 年");
        assertThat(stored("allergy_history")).isEqualTo("青霉素过敏");
    }

    @Test void clearingDisplayNameIsRejected() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"   "}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_DISPLAY_NAME"));

        assertThat(stored("display_name")).isEqualTo("张三");
    }

    @Test void newDemographicFieldsCanBeUpdated() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"gender":"FEMALE","heightCm":"165"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.changed").value(true))
            .andExpect(jsonPath("$.gender").value("FEMALE"))
            .andExpect(jsonPath("$.heightCm").value("165.00"));

        assertThat(stored("gender")).isEqualTo("FEMALE");
        assertThat(stored("height_cm")).isEqualTo("165.00");
    }

    @Test void blankHeightClearsButNullLeavesUnchanged() throws Exception {
        // 先写入一个值
        jdbc.update("UPDATE medication_profiles SET height_cm = 180 WHERE id = ?", profileId);
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"heightCm\":null}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.changed").value(false));
        assertThat(stored("height_cm")).isEqualTo("180.00");

        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"heightCm\":\"\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.changed").value(true));
        assertThat(stored("height_cm")).isNull();
    }

    @Test void invalidHeightOnUpdateIsRejected() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"heightCm\":\"165.555\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_HEIGHT"));
    }

    @Test void updatesPersonName() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"personName":"李四"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.personName").value("李四"))
            .andExpect(jsonPath("$.changed").value(true));

        assertThat(stored("person_name")).isEqualTo("李四");
    }

    @Test void clearingPersonNameIsRejected() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"personName":"   "}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_PERSON_NAME"));
    }

    /* ---------------- 档案类型编辑：归属迁移与约束 ---------------- */

    @Test void selfToDependentIsRejected() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileType\":\"DEPENDENT\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROFILE_TYPE_IMMUTABLE"));

        assertThat(stored("profile_type")).isEqualTo("SELF");
    }

    @Test void providingRelationDoesNotAllowChangingOwnership() throws Exception {
        mvc.perform(put("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"profileType":"DEPENDENT","dependentRelation":"FATHER"}
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROFILE_TYPE_IMMUTABLE"));

        assertThat(stored("profile_type")).isEqualTo("SELF");
        assertThat(stored("owner_user_id")).isEqualTo(owner.getId());
        assertThat(stored("primary_contact_user_id")).isNull();
    }

    @Test void dependentCannotBecomeCurrentOrPersonalEvenWithoutSelfProfile() throws Exception {
        jdbc.update("DELETE FROM medication_profiles WHERE id = ?", profileId);
        String dependentId = insertDependent("李大爷", owner.getId());

        mvc.perform(put("/api/v1/medication-profiles/{id}", dependentId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileType\":\"SELF\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROFILE_TYPE_IMMUTABLE"));

        mvc.perform(post("/api/v1/me/current-profile")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileId\":\"" + dependentId + "\"}"))
            .andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET current_profile_id=? WHERE id=?", dependentId, owner.getId());
        mvc.perform(get("/api/v1/me").header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.currentProfileId").value(nullValue()));
        assertThat(column(dependentId, "profile_type")).isEqualTo("DEPENDENT");
        assertThat(column(dependentId, "owner_user_id")).isNull();
        assertThat(column(dependentId, "primary_contact_user_id")).isEqualTo(owner.getId());
        assertThat(column(dependentId, "dependent_relation")).isNull();
    }

    @Test void dependentToSelfIsRejectedWhenSelfProfileExists() throws Exception {
        // @BeforeEach 已经建了一份本人型档案
        String dependentId = insertDependent("李大爷", owner.getId());

        mvc.perform(put("/api/v1/medication-profiles/{id}", dependentId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileType\":\"SELF\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROFILE_TYPE_IMMUTABLE"));

        assertThat(column(dependentId, "profile_type")).isEqualTo("DEPENDENT");
    }

    @Test void dependentToSelfIsRejectedWhileFamilyRelationActive() throws Exception {
        // 删掉本人档案，排除 SELF_PROFILE_EXISTS 的干扰，只验证家属授权拦截
        jdbc.update("DELETE FROM medication_profiles WHERE id = ?", profileId);
        String dependentId = insertDependent("李大爷", owner.getId());
        jdbc.update("""
            INSERT INTO family_relations(id, profile_id, related_user_id, relation_type, status)
            VALUES (?,?,?,'FAMILY','ACTIVE')
            """, UUID.randomUUID().toString(), dependentId, UUID.randomUUID().toString());

        mvc.perform(put("/api/v1/medication-profiles/{id}", dependentId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profileType\":\"SELF\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROFILE_TYPE_IMMUTABLE"));

        assertThat(column(dependentId, "profile_type")).isEqualTo("DEPENDENT");
    }

    private String insertDependent(String name, String primaryContactId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles
              (id, owner_user_id, primary_contact_user_id, created_by, profile_type, display_name, status)
            VALUES (?,NULL,?,?,'DEPENDENT',?,'ACTIVE')
            """, id, primaryContactId, primaryContactId, name);
        return id;
    }

    private String column(String id, String name) {
        return jdbc.queryForObject("SELECT " + name + " FROM medication_profiles WHERE id = ?", String.class, id);
    }
}
