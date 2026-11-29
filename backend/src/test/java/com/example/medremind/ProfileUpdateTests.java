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
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
        owner = new User(UUID.randomUUID().toString(), "u_" + System.nanoTime(), "hash", "本人");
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
}
