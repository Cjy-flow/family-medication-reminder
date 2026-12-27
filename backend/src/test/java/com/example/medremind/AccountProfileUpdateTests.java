package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.service.MedicationProfileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 「我的」页编辑个人资料的后端语义。
 *
 * 小程序把昵称和登录用户名放在同一个弹层里改，前端只做格式预检；
 * 真正决定「能不能改、改完还能不能登录」的是这里：
 * 1) 改名后旧 JWT 仍然有效（subject 是用户 id，不是用户名）；
 * 2) 新用户名可登录、旧用户名立即失效；
 * 3) 用户名重复返回 409，格式不合法返回 400，且失败时不落库。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:accountprofile",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
class AccountProfileUpdateTests {
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;
    @MockitoBean MedicationProfileService profiles;

    private final java.util.Map<String, String> phones = new java.util.HashMap<>();

    private String register(String username, String displayName) {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "用户"));
        String phone = MemberFixture.phone();
        phones.put(username, phone);
        return "Bearer " + MemberFixture.create(context, username, "pass12345", displayName, phone);
    }

    private String unique(String prefix) {
        // 注册用户名的约束是 4-64 位字母/数字/下划线，nanoTime 只有数字，前缀自带下划线
        return prefix + System.nanoTime();
    }

    @Test void renameKeepsCurrentSessionAndMovesLoginIdentity() throws Exception {
        String oldUsername = unique("rename_old_");
        String token = register(oldUsername, "旧昵称");
        String newUsername = unique("rename_new_");

        mvc.perform(put("/api/v1/me/profile").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "displayName", "新昵称", "username", newUsername))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("新昵称"))
            .andExpect(jsonPath("$.username").value(newUsername));

        // 旧令牌继续可用：JWT 的 subject 是用户 id，改名不该把人踢下线
        mvc.perform(get("/api/v1/me").header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("新昵称"))
            .andExpect(jsonPath("$.username").value(newUsername));

        mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phones.get(oldUsername), "password", "pass12345"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value(newUsername));
    }

    @Test void duplicateOrMalformedUsernameIsRejectedWithoutChangingAnything() throws Exception {
        String mine = unique("rename_mine_");
        String others = unique("rename_other_");
        String token = register(mine, "本人");
        register(others, "别人");

        mvc.perform(put("/api/v1/me/profile").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("displayName", "本人", "username", others))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("USERNAME_EXISTS"));

        // 中文或过短的用户名在 DTO 层就被拦下：这条路径不能成为绕过注册格式约束的后门
        mvc.perform(put("/api/v1/me/profile").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("displayName", "本人", "username", "张三"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mvc.perform(get("/api/v1/me").header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("本人"))
            .andExpect(jsonPath("$.username").value(mine));
    }
}
