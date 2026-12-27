package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 站点公告：发布 → 列表可见 → 下架 → 审计留痕，且每一步都经过管理员权限边界。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:adminannouncement",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminAnnouncementTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;

    User admin;

    @BeforeEach void setup() {
        for (String code : new String[]{"USER", "ADMIN"}) {
            if (!roles.existsById(code)) roles.save(new Role(code, code));
        }
        User u = new User(UUID.randomUUID().toString(), "notice_" + UUID.randomUUID().toString().replace("-", ""),
            encoder.encode("ExistingSecret123"), "公告管理员");
        u.addRole(roles.findById("ADMIN").orElseThrow());
        admin = users.saveAndFlush(u);
    }

    String auth() { return "Bearer " + jwt.create(admin); }

    @Test void publishOfflineAndAuditAnnouncement() throws Exception {
        String title = "系统维护通知-" + UUID.randomUUID();
        AdminDtos.AnnouncementRequest request = new AdminDtos.AnnouncementRequest(title, "本周日凌晨 2:00 至 4:00 维护，期间问答暂不可用。");
        String created = mvc.perform(post("/api/v1/admin/announcements").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.title").value(title))
            .andExpect(jsonPath("$.status").value("PUBLISHED"))
            .andExpect(jsonPath("$.publishedBy").value(admin.getId()))
            .andExpect(jsonPath("$.publishedAt").isNotEmpty())
            .andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).get("id").asText();

        mvc.perform(get("/api/v1/admin/announcements").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '" + id + "')].status", org.hamcrest.Matchers.hasItem("PUBLISHED")));

        mvc.perform(post("/api/v1/admin/announcements/" + id + "/offline").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OFFLINE"));
        assertThat(jdbc.queryForObject("SELECT status FROM announcements WHERE id = ?", String.class, id)).isEqualTo("OFFLINE");

        // 下架是幂等的，重复点不会写出第二条审计
        mvc.perform(post("/api/v1/admin/announcements/" + id + "/offline").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OFFLINE"));

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM audit_logs WHERE resource_id = ? AND action IN
            ('ADMIN_ANNOUNCEMENT_PUBLISH','ADMIN_ANNOUNCEMENT_OFFLINE')
            """, Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT content FROM announcements WHERE id = ?", String.class, id)).contains("维护");
    }

    @Test void blankTitleIsRejectedBeforeAnyWrite() throws Exception {
        mvc.perform(post("/api/v1/admin/announcements").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new AdminDtos.AnnouncementRequest(" ", "正文"))))
            .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM announcements WHERE title = ?", Integer.class, " ")).isZero();
    }
}
