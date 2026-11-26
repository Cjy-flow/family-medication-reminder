package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.jdbc.Sql;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理员路径的权限边界回归测试。
 *
 * 刻意不经过前端：前端路由守卫只是交互体验，真正的边界必须在后端生效，
 * 否则任何人拿到一个普通用户的令牌，就能直接调用管理员接口。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:authzdb",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminAuthorizationTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;

    /** 不依赖启动种子数据，保证测试可独立运行 */
    @BeforeEach void ensureBaseRole() {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "普通用户"));
    }

    /** 未登录访问管理员路径：401 */
    @Test void anonymousIsRejected() throws Exception {
        mvc.perform(get("/api/v1/admin/alarms"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    /** 已登录的普通用户访问管理员路径：403，而不是放行 */
    @Test void normalUserIsForbidden() throws Exception {
        String body = json.writeValueAsString(Map.of(
            "username", "authz_" + System.nanoTime(),
            "password", "passw0rd123",
            "displayName", "边界测试用户"
        ));
        String created = mvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        String token = json.readTree(created).get("accessToken").asText();

        mvc.perform(get("/api/v1/admin/alarms").header("Authorization", "Bearer " + token))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    /** 普通端点不受影响：注册后仍可正常读取自己的信息 */
    @Test void normalUserStillReachesOwnEndpoints() throws Exception {
        String body = json.writeValueAsString(Map.of(
            "username", "authz_me_" + System.nanoTime(),
            "password", "passw0rd123",
            "displayName", "边界测试用户"
        ));
        String created = mvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        String token = json.readTree(created).get("accessToken").asText();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.roles[0]").value("USER"));
    }
}
