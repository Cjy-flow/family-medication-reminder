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
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 密码登录连续失败限流（P0-3）。
 *
 * 短信验证码有 60 秒冷却 + 每小时上限、实名核验有失败上限，
 * 密码登录如果没有任何阻力，同一个手机号 / 管理员账号就能被无限次试密码。
 * 这里从 HTTP 入口验证：连续 5 次错密码 → 429 LOGIN_LOCKED；锁定期间密码正确也拒绝；
 * 登录成功清零；锁定只影响出错的那个账号，不连带别人。
 *
 * 使用默认配置 app.auth.password-max-attempts=5 / lock-minutes=10，
 * 因此本类也同时守住"默认就是 5 次锁 10 分钟"这个承诺。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:passwordthrottle;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false",
    "app.sms.cooldown-seconds=0"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class PasswordLoginThrottleTests {
    private static final String PASSWORD = "RightPass123";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ApplicationContext context;
    @Autowired RoleRepository roles;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "普通用户"));
        if (!roles.existsById("ADMIN")) roles.save(new Role("ADMIN", "管理员"));
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void phonePasswordLocksAfterFiveConsecutiveFailures() throws Exception {
        String phone = MemberFixture.phone();
        createPhoneAccount(phone, PASSWORD);

        for (int i = 0; i < 4; i++) {
            phonePasswordLogin(phone, "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"));
        }
        // 第 5 次错误当场返回 429，并告诉用户还要等几分钟
        phonePasswordLogin(phone, "wrong-password")
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"))
            .andExpect(jsonPath("$.message").value(containsString("10 分钟")));
        // 锁定期间即使输对密码也不放行，避免"猜中即解锁"
        phonePasswordLogin(phone, PASSWORD)
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
        // 没被锁的另一个账号照常登录：限流按账号隔离
        String other = MemberFixture.phone();
        createPhoneAccount(other, PASSWORD);
        phonePasswordLogin(other, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void successResetsTheFailureCounter() throws Exception {
        String phone = MemberFixture.phone();
        createPhoneAccount(phone, PASSWORD);

        for (int i = 0; i < 4; i++) {
            phonePasswordLogin(phone, "wrong-password").andExpect(status().isUnauthorized());
        }
        // 偶尔记错后输对：成功登录把计数清零
        phonePasswordLogin(phone, PASSWORD).andExpect(status().isOk());
        // 再错 4 次仍是普通 401 而不是被锁——证明之前那 4 次已清零
        for (int i = 0; i < 4; i++) {
            phonePasswordLogin(phone, "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"));
        }
        phonePasswordLogin(phone, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void passwordNotSetDoesNotCountAsWrongPassword() throws Exception {
        String phone = MemberFixture.phone();
        User account = createPhoneAccount(phone, PASSWORD);
        account.setPasswordSet(false); // 模拟纯验证码开户、还没设过密码的账号
        users.saveAndFlush(account);

        // 不该返回 PASSWORD_MISMATCH，也不计入失败次数：连点 6 次后设了密码仍能正常登录
        for (int i = 0; i < 6; i++) {
            phonePasswordLogin(phone, "anything-123")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));
        }
        account.setPasswordSet(true);
        users.saveAndFlush(account);
        phonePasswordLogin(phone, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void adminLoginIsThrottledIndependently() throws Exception {
        String adminName = "throttle_admin_" + System.nanoTime();
        createAdminAccount(adminName, PASSWORD);
        String phone = MemberFixture.phone();
        createPhoneAccount(phone, PASSWORD);

        for (int i = 0; i < 4; i++) {
            adminLogin(adminName, "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"));
        }
        adminLogin(adminName, "wrong-password")
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
        adminLogin(adminName, PASSWORD)
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
        // 用户名大小写不该绕过锁：同一管理员换大写再试仍是 429
        adminLogin(adminName.toUpperCase(), PASSWORD)
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));

        // 管理员被锁不影响普通用户手机号密码登录
        phonePasswordLogin(phone, PASSWORD).andExpect(status().isOk());
    }

    private User createPhoneAccount(String phone, String password) {
        Role userRole = roles.findById("USER").orElseThrow();
        User user = new User(UUID.randomUUID().toString(), "user_" + phone, encoder.encode(password), "限流测试用户");
        user.addRole(userRole);
        return MemberFixture.bindPhone(context, user, phone);
    }

    private void createAdminAccount(String username, String password) {
        User admin = new User(UUID.randomUUID().toString(), username, encoder.encode(password), "限流测试管理员");
        admin.addRole(roles.findById("USER").orElseThrow());
        admin.addRole(roles.findById("ADMIN").orElseThrow());
        users.saveAndFlush(admin);
    }

    private ResultActions phonePasswordLogin(String phone, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("phone", phone, "password", password))));
    }

    private ResultActions adminLogin(String username, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", password))));
    }
}