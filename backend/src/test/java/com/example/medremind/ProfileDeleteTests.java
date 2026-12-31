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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 档案删除：软删除（ARCHIVED）、仅所有者/主要联系人可删、删除当前档案后的回退。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:profiledelete;MODE=MySQL",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class ProfileDeleteTests {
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
              (id, owner_user_id, created_by, profile_type, display_name, person_name, status)
            VALUES (?,?,?,'SELF','张三的档案','张三','ACTIVE')
            """, profileId, owner.getId(), owner.getId());
    }

    private String bearer(User user) { return "Bearer " + jwt.create(user); }

    private String storedStatus(String id) {
        return jdbc.queryForObject("SELECT status FROM medication_profiles WHERE id = ?", String.class, id);
    }

    @Test void ownerCanDeleteAndProfileDisappearsFromList() throws Exception {
        mvc.perform(delete("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer(owner)))
            .andExpect(status().isNoContent());

        assertThat(storedStatus(profileId)).isEqualTo("ARCHIVED");
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", bearer(owner)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(0));
    }

    @Test void primaryContactCanDeleteDependentProfile() throws Exception {
        jdbc.update("DELETE FROM medication_profiles WHERE id = ?", profileId);
        String dependentId = insertDependent("李大爷", owner.getId());

        mvc.perform(delete("/api/v1/medication-profiles/{id}", dependentId)
                .header("Authorization", bearer(owner)))
            .andExpect(status().isNoContent());

        assertThat(storedStatus(dependentId)).isEqualTo("ARCHIVED");
    }

    @Test void unrelatedUserCannotDelete() throws Exception {
        User other = MemberFixture.adult(new User(UUID.randomUUID().toString(), "u_" + System.nanoTime(), "hash", "路人"));
        other.addRole(roles.findById("USER").orElseThrow());
        users.save(other);

        mvc.perform(delete("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer(other)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("PROFILE_NOT_FOUND"));

        assertThat(storedStatus(profileId)).isEqualTo("ACTIVE");
    }

    @Test void deletingCurrentProfileDoesNotFallBackToDependentProfile() throws Exception {
        String secondId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles
              (id, owner_user_id, primary_contact_user_id, created_by, profile_type, display_name, person_name, status)
            VALUES (?,NULL,?,?,'DEPENDENT','李大爷的档案','李大爷','ACTIVE')
            """, secondId, owner.getId(), owner.getId());
        jdbc.update("UPDATE users SET current_profile_id = ? WHERE id = ?", profileId, owner.getId());

        mvc.perform(delete("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer(owner)))
            .andExpect(status().isNoContent());

        assertThat(users.findById(owner.getId()).orElseThrow().getCurrentProfileId()).isNull();
        assertThat(storedStatus(secondId)).isEqualTo("ACTIVE");
    }

    @Test void deletingLastProfileClearsCurrentProfile() throws Exception {
        jdbc.update("UPDATE users SET current_profile_id = ? WHERE id = ?", profileId, owner.getId());

        mvc.perform(delete("/api/v1/medication-profiles/{id}", profileId)
                .header("Authorization", bearer(owner)))
            .andExpect(status().isNoContent());

        assertThat(users.findById(owner.getId()).orElseThrow().getCurrentProfileId()).isNull();
    }

    private String insertDependent(String name, String primaryContactId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles
              (id, owner_user_id, primary_contact_user_id, created_by, profile_type, display_name, person_name, status)
            VALUES (?,NULL,?,?,'DEPENDENT',?,?,'ACTIVE')
            """, id, primaryContactId, primaryContactId, name, name);
        return id;
    }
}
