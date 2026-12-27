package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.PasswordResetService;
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
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:adminusers", "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminUserManagementTests {
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean MedicationProfileService profiles;
    @MockitoBean PasswordResetService resets;
    User admin;
    User normal;
    String normalPhone;

    @BeforeEach void setup() {
        for (String code : new String[]{"USER", "ADMIN"}) if (!roles.existsById(code)) roles.save(new Role(code, code));
        admin = account(true);
        normalPhone = MemberFixture.phone();
        normal = MemberFixture.bindPhone(context, account(false), normalPhone);
    }
    User account(boolean adminRole) {
        User u = new User(UUID.randomUUID().toString(), "acct_" + UUID.randomUUID().toString().replace("-", ""), encoder.encode("ExistingSecret123"), "测试");
        u.addRole(roles.findById(adminRole ? "ADMIN" : "USER").orElseThrow());
        return users.saveAndFlush(u);
    }
    String auth(User u) { return "Bearer " + jwt.create(u); }
    String body(Object value) throws Exception { return json.writeValueAsString(value); }
    User createTest() throws Exception {
        String name = "test_" + UUID.randomUUID().toString().replace("-", "");
        mvc.perform(post("/api/v1/admin/users/test").header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("username", name, "displayName", "测试用户", "password", "CreateSecret123"))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.testAccount").value(true)).andExpect(jsonPath("$.roles[0]").value("USER"));
        return users.findByUsername(name).orElseThrow();
    }
    @Test void testAccountCreationAndPasswordAreRealAndAuditedWithoutSecrets() throws Exception {
        String phone = MemberFixture.phone();
        User target = MemberFixture.bindPhone(context, createTest(), phone);
        assertThat(encoder.matches("CreateSecret123", target.getPasswordHash())).isTrue();
        String old = auth(target);
        mvc.perform(post("/api/v1/admin/users/" + target.getId() + "/test-password").header("Authorization", auth(admin))
            .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("password", "ChangedSecret123"))))
            .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization", old)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("phone", phone, "password", "CreateSecret123")))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("phone", phone, "password", "ChangedSecret123"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(false));
        String summaries = String.join(" ", jdbc.queryForList("SELECT summary FROM audit_logs WHERE actor_id = ?", String.class, admin.getId()));
        assertThat(summaries).doesNotContain("CreateSecret123", "ChangedSecret123");
        mvc.perform(post("/api/v1/admin/users/test").header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("username", target.getUsername(), "displayName", "重复", "password", "CreateSecret123"))))
            .andExpect(status().isConflict());
    }
    @Test void banningAndUnbanningRevokesSessionsAndNeverPurgesBannedUsers() throws Exception {
        String old=auth(normal),base="/api/v1/admin/users/"+normal.getId();
        var request=Map.of("confirmedUsername",normal.getUsername(),"reason","虚构测试：管理员封禁");
        mvc.perform(post(base+"/ban").header("Authorization",auth(normal)).contentType(MediaType.APPLICATION_JSON).content(body(request))).andExpect(status().isForbidden());
        mvc.perform(post(base+"/ban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername","wrong","reason","test")))).andExpect(status().isBadRequest());
        mvc.perform(post(base+"/ban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(request))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization",old)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON).content(body(Map.of("phone",normalPhone,"password","ExistingSecret123")))).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCOUNT_BANNED"));
        assertThat(users.findClosedAccounts()).noneMatch(u->u.getId().equals(normal.getId()));
        mvc.perform(post("/api/v1/admin/users/closed/purge").header("Authorization",auth(admin))).andExpect(status().isOk());
        assertThat(users.findById(normal.getId())).isPresent();
        mvc.perform(post(base+"/unban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(request))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization",old)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON).content(body(Map.of("phone",normalPhone,"password","ExistingSecret123")))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE resource_id=? AND action IN ('ADMIN_USER_BAN','ADMIN_USER_UNBAN')",Integer.class,normal.getId())).isEqualTo(2);
    }
    @Test void sharedHistoryDoesNotPreventPermanentAdministrativeClosure() throws Exception {
        String leaflet=UUID.randomUUID().toString();jdbc.update("INSERT INTO medicine_leaflets(id,reviewed_by) VALUES(?,?)",leaflet,normal.getId());
        String token=auth(normal),base="/api/v1/admin/users/"+normal.getId();
        mvc.perform(post(base+"/close-account").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername",normal.getUsername())))).andExpect(status().isNoContent());
        assertThat(users.findById(normal.getId()).orElseThrow().getClosedAt()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT reviewed_by FROM medicine_leaflets WHERE id=?",String.class,leaflet)).isEqualTo(normal.getId());
        mvc.perform(get("/api/v1/me").header("Authorization",token)).andExpect(status().isUnauthorized());
        mvc.perform(post(base+"/unban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername",normal.getUsername(),"reason","尝试恢复")))).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON).content(body(Map.of("phone",normalPhone,"password","ExistingSecret123")))).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCOUNT_CLOSED"));
    }
    @Test void statusChangesRequireReasonsAndProtectAdministrators() throws Exception {
        mvc.perform(post("/api/v1/admin/users/"+normal.getId()+"/ban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername",normal.getUsername(),"reason"," ")))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/admin/users/"+admin.getId()+"/ban").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername",admin.getUsername(),"reason","test")))).andExpect(status().isConflict());
        User another=account(true);
        mvc.perform(post("/api/v1/admin/users/"+another.getId()+"/close-account").header("Authorization",auth(admin)).contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername",another.getUsername())))).andExpect(status().isConflict());
    }
    @Test void closureRequiresMatchingConfirmationAndDeletesAccount() throws Exception {
        String old = auth(normal);
        String path = "/api/v1/admin/users/" + normal.getId() + "/close-account";
        mvc.perform(post(path).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("confirmedUsername", "wrong")))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/me").header("Authorization", old)).andExpect(status().isOk());
        mvc.perform(post(path).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("confirmedUsername", normal.getUsername())))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization", old)).andExpect(status().isUnauthorized());
        // 注销即物理删除：账号行不在了，登录只能报"账号不存在"，用户名随删除释放
        assertThat(users.findById(normal.getId())).isEmpty();
        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("phone",normalPhone,"password","ExistingSecret123"))))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        MemberFixture.create(context, normal.getUsername(), "AnotherSecret123", "重新注册", normalPhone);
    }

    @Test void purgeRemovesLegacyClosedAccounts() throws Exception {
        User legacy = account(false);
        // 模拟旧逻辑留下的残留行：只停用、不删除
        jdbc.update("update users set status = 'DISABLED', closed_at = CURRENT_TIMESTAMP where id = ?", legacy.getId());
        mvc.perform(post("/api/v1/admin/users/closed/purge").header("Authorization", auth(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deleted").value(1))
            .andExpect(jsonPath("$.skipped").isEmpty());
        assertThat(users.findById(legacy.getId())).isEmpty();
        // 再清一次应当无事可做，而不是报错
        mvc.perform(post("/api/v1/admin/users/closed/purge").header("Authorization", auth(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deleted").value(0));
    }
    @Test void nonAdminAndNormalAccountPasswordOverrideAreBlocked() throws Exception {
        for (String path : new String[]{"/api/v1/admin/users/test", "/api/v1/admin/users/" + admin.getId() + "/close-account", "/api/v1/admin/users/" + admin.getId() + "/test-password"}) {
            mvc.perform(post(path).header("Authorization", auth(normal)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/admin/users/" + normal.getId() + "/test-password").header("Authorization", auth(admin))
            .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("password", "ChangedSecret123"))))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_TEST_ACCOUNT"));
        mvc.perform(post("/api/v1/admin/users/" + admin.getId() + "/close-account").header("Authorization", auth(admin))
            .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("confirmedUsername", admin.getUsername()))))
            .andExpect(status().isConflict());
    }
}
