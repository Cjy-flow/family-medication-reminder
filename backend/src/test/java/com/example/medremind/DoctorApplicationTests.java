package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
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

import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 医生角色下线回归测试。
 *
 * 客户端分工调整后（见 V27 迁移）：微信小程序承担普通用户与家属的全部功能，
 * Web 端只保留管理员后台，系统内不再有 DOCTOR / REVIEW_DOCTOR 角色。
 *
 * 原先这个类验证"医生资质申请的身份互斥"，但申请入口与审核接口都已移除。
 * 与其删除测试，这里改为验证下线本身：任何医生专属端点都不能再被调用，
 * 即使账号被手工授予 DOCTOR 角色也一样——防止有人误把旧 Controller 加回来。
 *
 * 历史表（doctor_profiles / doctor_plan_invitations 等）保留作审计留档，
 * 因此这里只验证 HTTP 入口，不验证数据清理。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:doctorapply;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class DoctorApplicationTests {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;

    private String applicantToken;
    private String adminToken;

    @BeforeEach
    void prepareAccounts() throws Exception {
        ensureRole("USER", "普通用户");
        ensureRole("ADMIN", "管理员");

        String suffix = String.valueOf(System.nanoTime());
        String registered = mvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "username", "apply_" + suffix,
                    "password", "passw0rd123",
                    "displayName", "资质申请人"))))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        applicantToken = json.readTree(registered).get("accessToken").asText();

        User admin = new User(UUID.randomUUID().toString(), "admin_" + suffix,
            encoder.encode("passw0rd123"), "测试管理员");
        admin.addRole(roles.findById("ADMIN").orElseThrow());
        users.save(admin);

        String loggedIn = mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "username", admin.getUsername(),
                    "password", "passw0rd123"))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        adminToken = json.readTree(loggedIn).get("accessToken").asText();
    }

    /** 资质申请、申请资料、后台审核三个入口都不再暴露 */
    @Test
    void doctorApplicationEndpointsAreRetired() throws Exception {
        mvc.perform(post("/api/v1/doctor/applications")
                .header("Authorization", "Bearer " + applicantToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"applyRole\":\"DOCTOR\",\"realName\":\"测试医生\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/doctor/profile")
                .header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/doctor-reviews?status=PENDING")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isNotFound());
    }

    /** 即使数据库里还残留 DOCTOR 角色记录，也不能凭它访问医生端点 */
    @Test
    void residualDoctorRoleGrantDoesNotReopenDoctorEndpoints() throws Exception {
        ensureRole("DOCTOR", "医生（历史留档）");
        jdbc.update("INSERT INTO medical_institutions (id, name, institution_code, status) VALUES (?,?,?,?)",
            UUID.randomUUID().toString(), "测试市第一社区医院",
            "TEST-INST-" + System.nanoTime(), "ACTIVE");
        mvc.perform(get("/api/v1/doctor/profile")
                .header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isNotFound());
    }

    private void ensureRole(String code, String name) {
        if (!roles.existsById(code)) roles.save(new Role(code, name));
    }
}
