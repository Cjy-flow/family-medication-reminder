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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 新增管理端接口的权限回归。
 *
 * 这些端点没有加 @PreAuthorize，权限完全依赖 SecurityConfig 的 ADMIN_PATHS。
 * 一旦有人把某个路径写成 /api/v1/adminX 或漏进其他前缀，这里的 403 就会变成 200，
 * 所以逐个端点都测一遍，而不是只测列表接口。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:medadminauthz",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class MedicineAdminAuthorizationTests {
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;

    String token;

    @BeforeEach void prepareUser() throws Exception {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "普通用户"));
        String username = "medauthz_" + System.nanoTime();
        token = MemberFixture.create(context, username, "passw0rd123", "普通用户", MemberFixture.phone());
    }

    @Test void normalUserCannotReachAnyCatalogEndpoint() throws Exception {
        for (String path : new String[]{
            "/api/v1/admin/medicines",
            "/api/v1/admin/medicine-categories",
            "/api/v1/admin/medicine-interactions",
            "/api/v1/admin/announcements",
            "/api/v1/admin/ai-conversations"
        }) {
            mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
    }

    @Test void normalUserCannotWriteCatalogOrReviewAi() throws Exception {
        mvc.perform(post("/api/v1/admin/medicines").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/admin/medicines/any-id").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/medicines/any-id/status").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/medicine-categories").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/medicine-interactions").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/announcements").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/ai-conversations/any-id/review").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/admin/ai-conversations/any-id").header("Authorization", "Bearer " + token))
            .andExpect(status().isForbidden());
    }

    @Test void anonymousCallsStillGetUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/admin/medicines"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(post("/api/v1/admin/announcements").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
    }
}
