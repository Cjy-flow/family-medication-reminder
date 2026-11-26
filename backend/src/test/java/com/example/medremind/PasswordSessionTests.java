package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.PasswordResetService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:passwordsessions",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class PasswordSessionTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;
    @Autowired UserRepository users;
    // 保留真实鉴权、密码哈希和数据库更新，隔离非 JPA 的档案/重置申请业务表。
    @MockitoBean MedicationProfileService profiles;
    @MockitoBean PasswordResetService passwordResets;

    private String register(String username) throws Exception {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "普通用户"));
        String response = mvc.perform(post("/api/v1/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username,
                "password", "oldpass123", "displayName", "会话测试"))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("accessToken").asText();
    }

    private String login(String username, String password) throws Exception {
        String response = mvc.perform(post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", password))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("accessToken").asText();
    }

    @Test void passwordChangeRevokesEveryDeviceAndRequiresNewPassword() throws Exception {
        String username = "sessions_" + System.nanoTime();
        String firstDevice = register(username);
        String secondDevice = login(username, "oldpass123");
        String unrelated = register("other_" + System.nanoTime());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + secondDevice))
            .andExpect(status().isOk());

        mvc.perform(post("/api/v1/me/password").header("Authorization", "Bearer " + firstDevice)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("currentPassword", "oldpass123", "newPassword", "newpass456"))))
            .andExpect(status().isNoContent());

        for (String token : new String[]{firstDevice, secondDevice}) {
            mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
            mvc.perform(post("/api/v1/me/password").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", "newpass456", "newPassword", "another789"))))
                .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "oldpass123"))))
            .andExpect(status().isUnauthorized());
        String fresh = login(username, "newpass456");
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + fresh))
            .andExpect(status().isOk());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + unrelated))
            .andExpect(status().isOk());
    }

    @Test void closingAccountDeletesUserAndReleasesUsername() throws Exception {
        String username = "closed_" + System.nanoTime();
        String token = register(username);
        String secondDevice = login(username, "oldpass123");
        String otherAccount = register("unaffected_" + System.nanoTime());
        mvc.perform(post("/api/v1/me/close-account").header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("currentPassword", "oldpass123"))))
            .andExpect(status().isNoContent());
        for (String oldToken : new String[]{token, secondDevice}) {
            mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
            mvc.perform(post("/api/v1/me/close-account").header("Authorization", "Bearer " + oldToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"oldpass123\"}"))
                .andExpect(status().isUnauthorized());
        }
        // 注销即物理删除：账号行不在了，登录只能报"账号不存在"
        assertTrue(users.findByUsername(username).isEmpty());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "oldpass123"))))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        // 用户名随删除释放，可以用原名重新注册
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "newpass123", "displayName", "测试"))))
            .andExpect(status().isCreated());
        assertTrue(users.findByUsername(username).isPresent());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + otherAccount))
            .andExpect(status().isOk());
    }

    @Test void invalidClosurePasswordDoesNotDisableAccount() throws Exception {
        String username = "close_fail_" + System.nanoTime();
        String token = register(username);
        for (String body : new String[]{"{}", "{\"currentPassword\":\"wrongpass\"}"}) {
            mvc.perform(post("/api/v1/me/close-account").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());
        assertNull(users.findByUsername(username).orElseThrow().getClosedAt());
        login(username, "oldpass123");
    }

    @Test void anonymousCannotCloseAccount() throws Exception {
        mvc.perform(post("/api/v1/me/close-account").contentType(MediaType.APPLICATION_JSON)
            .content("{\"currentPassword\":\"oldpass123\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test void failedPasswordChangeKeepsSessionsValid() throws Exception {
        String token = register("failed_" + System.nanoTime());
        mvc.perform(post("/api/v1/me/password").header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("currentPassword", "wrongpass", "newPassword", "newpass456"))))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());
    }
}
