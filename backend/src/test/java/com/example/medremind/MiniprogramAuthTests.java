package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.AdminRepository;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.AgeRegistrationService;
import com.example.medremind.service.RealNameProvider;
import com.example.medremind.service.DemoModeGuard;
import com.example.medremind.service.CryptoService;
import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.context.jdbc.SqlMergeMode;
import java.time.LocalDateTime;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 小程序账号体系的端到端（MockMvc + H2）测试：
 * 手机号验证码登录、分龄开户、历史微信绑定/解绑、实名认证四态。
 *
 * 这些用例不依赖真实短信、微信、实名服务：
 * 演示 Provider 与环境开关让整条链路可重复跑，正是毕设要证明的"可测试性"。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:miniprogramauth;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    // 测试里要连续发码，关掉 60 秒冷却；生产/演示默认仍是 60 秒
    "app.sms.cooldown-seconds=0",
    "app.realname.mock-pending-seconds=1"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class MiniprogramAuthTests {

    private static final String VALID_ID_X = "11010519491231002X";
    private static final String VALID_ID_ADULT = "110101199003077758";
    private static final String VALID_ID_PENDING = "110101200001010010";
    private static final String VALID_ID_MINOR = "110101201501010011";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminRepository adminUsers;
    @Autowired PasswordEncoder encoder;
    @Autowired com.example.medremind.repository.UserRepository users;
    @org.springframework.beans.factory.annotation.Value("${app.jwt.secret}")
    String signingKey;

    // 登录响应里要读"当前档案"，测试不关心档案数据，隔离掉避免依赖整套业务表
    @MockitoBean MedicationProfileService profiles;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.example.medremind.service.WeChatService wechatProvider;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM guardian_consents");
        jdbc.update("DELETE FROM registration_sessions");
        if (!roles.existsById("USER")) roles.save(new Role("USER", "普通用户"));
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM users");
    }

    /* ------------------------------- 手机号验证码 ------------------------------- */

    @Test
    void demoSmsCodesAreNotFixed() throws Exception {
        String phone = uniquePhone();
        String first = demoCode(sendCode(phone, "LOGIN"));
        String second = demoCode(sendCode(phone, "LOGIN"));
        String third = demoCode(sendCode(phone, "LOGIN"));
        assertTrue(!first.equals(second) || !second.equals(third), "演示环境不应使用固定验证码");
        loginByPhone(phone, third);
    }

    @Test
    void phoneLoginCreatesAccountOnceAndKeepsSessionForSevenDays() throws Exception {
        String phone = "13000000001";

        JsonNode send = sendCode(phone, "LOGIN");
        assertTrue(send.get("demo").asBoolean());

        String code = demoCode(send);
        mvc.perform(post("/api/v1/auth/login/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", wrongCode(code)))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));
        assertEquals(0, userCount());
        JsonNode first = loginByPhone(phone, code);
        assertTrue(first.get("newUser").asBoolean(), "首次登录应新建账号");
        assertEquals(phone.substring(0, 3) + "****" + phone.substring(7), first.get("phoneMasked").asText());
        // 7 天 = 604800 秒；这是 md 要求的登录态时长
        assertEquals(604800, first.get("expiresIn").asLong());
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + first.path("accessToken").asText()))
            .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/auth/login/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", code))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SMS_CODE_EXPIRED"));

        JsonNode second = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        assertThat(second.get("newUser").asBoolean()).isFalse();
        assertEquals(first.get("userId").asText(), second.get("userId").asText(), "同一手机号不能建出两个账号");
        assertEquals(1, userCount());
    }

    @Test
    void wrongSmsCodeIsRejectedWithoutConsumingTheCode() throws Exception {
        String phone = uniquePhone();
        String code = demoCode(sendCode(phone, "LOGIN"));

        mvc.perform(post("/api/v1/auth/login/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", wrongCode(code)))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));

        // 输错一次后，正确的验证码仍然可用
        loginByPhone(phone, code);
    }

    @Test
    void registerRejectsAnAlreadyRegisteredPhone() throws Exception {
        String phone = uniquePhone();
        loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));

        String code = demoCode(sendCode(phone, "REGISTER"));
        mvc.perform(post("/api/v1/auth/register/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", code, "displayName", "重复注册"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PHONE_ALREADY_REGISTERED"));
    }

    @Test
    void registerCreatesAccountWithDisplayName() throws Exception {
        String phone = uniquePhone();
        String code = demoCode(sendCode(phone, "REGISTER"));

        JsonNode response = body(mvc.perform(post("/api/v1/auth/register/phone")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", code, "displayName", "陈先生"))))
            .andExpect(status().isOk()).andReturn());
        assertEquals(0,userCount());
        response=complete(response,30);

        assertEquals("陈先生", response.get("displayName").asText());
        assertTrue(response.get("newUser").asBoolean());
    }

    /* --------------------------------- 微信登录 -------------------------------- */

    @Test
    void wechatLoginBindsPhoneThenCanLoginAndUnbind() throws Exception {
        String deviceId = "device-" + System.nanoTime();
        String phone = uniquePhone();

        JsonNode member=loginByPhone(phone,demoCode(sendCode(phone,"LOGIN")));
        JsonNode login = wechatLogin(deviceId);
        assertThat(login.get("bound").asBoolean()).isFalse();
        String ticket = login.get("bindTicket").asText();
        assertThat(ticket).isNotBlank();

        String code = demoCode(sendCode(phone, "BIND"));
        JsonNode bound = body(mvc.perform(post("/api/v1/auth/wechat/bind-phone")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("bindTicket", ticket, "phone", phone,
                    "code", code, "displayName", "微信用户"))))
            .andExpect(status().isOk()).andReturn());
        String token = bound.get("accessToken").asText();
        assertEquals(member.get("userId"), bound.get("userId"));

        // 同一个 deviceId（模拟同一个微信号）再次登录应直接进入同一账号
        JsonNode again = wechatLogin(deviceId);
        assertThat(again.get("bound").asBoolean()).isTrue();
        assertEquals(bound.get("userId").asText(), again.get("session").get("userId").asText());

        // 解绑必须带绑定手机号的短信验证码（与绑定码场景隔离）
        JsonNode unbindCode = body(mvc.perform(post("/api/v1/me/wechat/unbind/code")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andReturn());
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("smsCode", demoCode(unbindCode)))))
            .andExpect(status().isNoContent());

        JsonNode afterUnbind = wechatLogin(deviceId);
        assertThat(afterUnbind.get("bound").asBoolean()).isFalse();
        // 解绑后手机号仍然可以短信登录
        loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
    }

    /**
     * 解绑安全校验：未绑定拒绝、无验证码拒绝、错码拒绝且不消费、场景隔离、
     * 重复解绑明确冲突。证明"微信登录不再关联本账号"之外，也不会被一次登录态随便解绑。
     */
    @Test
    void wechatUnbindRequiresSmsCodeAndReportsEveryState() throws Exception {
        String phone = uniquePhone();
        String device = "unbind-" + System.nanoTime();

        // 未绑定微信时不能发解绑码，也不能解绑
        JsonNode account = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        String token = account.path("accessToken").asText();
        mvc.perform(post("/api/v1/me/wechat/unbind/code").header("Authorization", "Bearer " + token))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WECHAT_NOT_BOUND"));
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"smsCode\":\"123456\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WECHAT_NOT_BOUND"));

        // 绑定微信
        String ticket = wechatLogin(device).get("bindTicket").asText();
        bindRequest(phone, ticket).andExpect(status().isOk());

        // 无验证码 / 格式非法 → 400
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"smsCode\":\"12a456\"}"))
            .andExpect(status().isBadRequest());

        // 场景隔离：此时还没有解绑码，拿一枚绑定场景的码去解绑应失败（找不到 WECHAT_UNBIND 码）
        String bindSceneCode = demoCode(sendCode(phone, "BIND"));
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("smsCode", bindSceneCode))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SMS_CODE_EXPIRED"));

        JsonNode sent = body(mvc.perform(post("/api/v1/me/wechat/unbind/code")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andReturn());
        String code = demoCode(sent);
        assertEquals(com.example.medremind.service.PhoneNumbers.mask(phone), sent.path("phoneMasked").asText());

        // 解绑码本身错误：拒绝且不计入成功，正确码仍可用
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("smsCode", wrongCode(code)))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));
        // 错码不消费，正确码仍可用
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.wechatBound").value(true));

        // 正确验证码解绑成功
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("smsCode", code))))
            .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.wechatBound").value(false));
        // 解绑后微信登录不再关联本账号
        assertThat(wechatLogin(device).path("bound").asBoolean()).isFalse();

        // 重复解绑：明确冲突而非静默成功
        JsonNode repeatCode = body(mvc.perform(post("/api/v1/me/wechat/unbind/code")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isConflict()).andReturn());
        assertThat(repeatCode.path("code").asText()).isEqualTo("WECHAT_NOT_BOUND");
        mvc.perform(post("/api/v1/me/wechat/unbind").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("smsCode", code))))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WECHAT_NOT_BOUND"));
        // 解绑后手机号仍可登录
        loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
    }

    @Test
    void wechatWithoutVerifiedPhoneAndLegacyRegistrationDoNotIssueSessions() throws Exception {
        String phone = uniquePhone();
        String device = "legacy-" + System.nanoTime();
        bindRequest(phone, wechatLogin(device).get("bindTicket").asText()).andExpect(status().isConflict());
        assertEquals(0,userCount());
        loginByPhone(phone,demoCode(sendCode(phone,"LOGIN")));
        bindRequest(phone, wechatLogin(device).get("bindTicket").asText()).andExpect(status().isOk());
        String userId = wechatLogin(device).at("/session/userId").asText();
        jdbc.update("UPDATE users SET phone = NULL, phone_hash = NULL WHERE id = ?", userId);
        mvc.perform(post("/api/v1/auth/wechat/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", "legacy-test", "deviceId", device))))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WECHAT_LEGACY_ACCOUNT"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", "old-test", "password", "testPass123", "displayName", "旧会员"))))
            .andExpect(status().isNotFound());
    }

    @Test
    void conflictingBindingsNeverTransferAccounts() throws Exception {
        String a = uniquePhone(), b = uniquePhone();
        String firstId = loginByPhone(a, demoCode(sendCode(a, "LOGIN"))).get("userId").asText();
        String secondId = loginByPhone(b, demoCode(sendCode(b, "LOGIN"))).get("userId").asText();
        String device = "first-" + System.nanoTime();
        String ticket = wechatLogin(device).get("bindTicket").asText();
        String other = wechatLogin("other-" + System.nanoTime()).get("bindTicket").asText();
        bindRequest(a, ticket).andExpect(status().isOk());
        bindRequest(a, other).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PHONE_BOUND_TO_OTHER_WECHAT"));
        bindRequest(b, ticket).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("WECHAT_BOUND_TO_OTHER_PHONE"));
        assertEquals(firstId, wechatLogin(device).at("/session/userId").asText());
        assertEquals(secondId, loginByPhone(b, demoCode(sendCode(b, "LOGIN"))).get("userId").asText());
        assertEquals(2, userCount());
    }

    private org.springframework.test.web.servlet.ResultActions bindRequest(String phone, String ticket) throws Exception {
        String code = demoCode(sendCode(phone, "BIND"));
        return mvc.perform(post("/api/v1/auth/wechat/bind-phone").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("phone", phone, "code", code, "bindTicket", ticket))));
    }

    @Test
    void bindingWechatToExistingPhoneAccountLinksItInsteadOfCreatingDuplicate() throws Exception {
        String phone = uniquePhone();
        String deviceId = "bind-existing-" + System.nanoTime();

        JsonNode phoneLogin = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        String existingUserId = phoneLogin.get("userId").asText();

        JsonNode wechat = wechatLogin(deviceId);
        String code = demoCode(sendCode(phone, "BIND"));
        JsonNode bound = body(mvc.perform(post("/api/v1/auth/wechat/bind-phone")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("bindTicket", wechat.get("bindTicket").asText(),
                    "phone", phone, "code", code))))
            .andExpect(status().isOk()).andReturn());

        assertEquals(existingUserId, bound.get("userId").asText(), "已有手机号账号应被复用，不能另建一个");
        assertThat(bound.get("newUser").asBoolean()).isFalse();
        assertEquals(1, userCount());

        JsonNode again = wechatLogin(deviceId);
        assertThat(again.get("bound").asBoolean()).isTrue();
        assertEquals(existingUserId, again.get("session").get("userId").asText());
    }

    @Test
    void wechatLoginWithoutConfigurationUsesMockOpenidOnlyInDemoMode() throws Exception {
        JsonNode first = wechatLogin("same-device");
        JsonNode second = wechatLogin("same-device");

        assertThat(first.get("bound").asBoolean()).isFalse();
        assertThat(first.get("demo").asBoolean()).isTrue();
        assertThat(first.get("bindTicket").asText()).isNotBlank();
        assertThat(second.get("bindTicket").asText()).isNotBlank();
    }

    /* --------------------------------- 实名认证 -------------------------------- */

    @Test
    void realNameVerificationCoversAllFourStates() throws Exception {
        // 1. 已认证
        String token = phoneToken();
        JsonNode verified = submitRealName(token, "张三", VALID_ID_X);
        assertEquals("VERIFIED", verified.get("status").asText());
        assertEquals("张**", verified.get("realNameMasked").asText());
        assertEquals("1****002X", verified.get("idCardMasked").asText());
        assertThat(verified.get("verifiedAt").asText()).isNotBlank();

        JsonNode status = body(mvc.perform(get("/api/v1/me/real-name")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VERIFIED")).andReturn());
        assertEquals("张**", status.get("realNameMasked").asText());

        // 2. 同号重复认证 / 已认证后再次提交
        mvc.perform(post("/api/v1/me/real-name").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("realName", "张三", "idCardNo", VALID_ID_X))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("REAL_NAME_ALREADY_VERIFIED"));

        // 3. 失败 → 可重新提交
        String failToken = phoneToken();
        JsonNode failed = submitRealName(failToken, "王失败", VALID_ID_ADULT);
        assertEquals("FAILED", failed.get("status").asText());
        assertThat(failed.get("failReason").asText()).isNotBlank();
        assertEquals(4, failed.get("attemptsRemaining").asInt());

        // 4. 认证中 → 等待 Mock 异步完成 → 已认证
        JsonNode pending = submitRealName(failToken, "李审核", VALID_ID_PENDING);
        assertEquals("PENDING", pending.get("status").asText());
        assertThat(pending.get("pendingSecondsLeft").asLong()).isGreaterThanOrEqualTo(0);

        Thread.sleep(1200);
        mvc.perform(get("/api/v1/me/real-name").header("Authorization", "Bearer " + failToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("VERIFIED"));

        // 资料页走 /me，也要能推进到点的 PENDING，不能只在实名页才刷新
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + failToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.realNameStatus").value("VERIFIED"));
    }

    @Test
    void realNameRejectsUnderageAndInvalidChecksum() throws Exception {
        String token = phoneToken();

        mvc.perform(post("/api/v1/me/real-name").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("realName", "小明", "idCardNo", VALID_ID_MINOR))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REAL_NAME_UNDERAGE"));

        mvc.perform(post("/api/v1/me/real-name").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("realName", "张三", "idCardNo", "110105194912310021"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_ID_CARD"));
    }

    @Test
    void currentUserExposesOnlyMaskedSensitiveFields() throws Exception {
        String token = phoneToken();
        submitRealName(token, "张三", VALID_ID_X);

        JsonNode me = body(mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andReturn());

        assertThat(me.get("phoneMasked").asText()).contains("****");
        assertEquals("VERIFIED", me.get("realNameStatus").asText());
        assertEquals("张**", me.get("realNameMasked").asText());
        assertEquals("1****002X", me.get("idCardMasked").asText());
        // 响应里不允许出现完整证件号
        assertThat(me.toString()).doesNotContain(VALID_ID_X);
    }

    @Test
    void realNameEndpointsRequireLogin() throws Exception {
        mvc.perform(get("/api/v1/me/real-name")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/me/real-name").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("realName", "张三", "idCardNo", VALID_ID_X))))
            .andExpect(status().isUnauthorized());
    }

    /* ----------------------------- 手机号账号设置密码 ----------------------------- */

    @Test
    void phoneAccountAfterAdminResetMustChangeTemporaryPassword() throws Exception {
        String phone = uniquePhone();
        JsonNode created = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        String id = created.get("userId").asText();
        assertEquals(1, adminUsers.resetPassword(id, encoder.encode("TemporaryForTest")));
        assertTrue(jdbc.queryForObject("SELECT password_set FROM users WHERE id=?", Boolean.class, id));

        // 模拟旧版重置漏写 password_set 的存量账号。
        jdbc.update("UPDATE users SET password_set=FALSE WHERE id=?", id);
        JsonNode signedIn = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        assertTrue(signedIn.get("mustChangePassword").asBoolean());
        String auth = "Bearer " + signedIn.get("accessToken").asText();
        mvc.perform(get("/api/v1/me").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(true));
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", auth))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mvc.perform(post("/api/v1/me/password").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                    "currentPassword", "IncorrectForTest", "newPassword", "ChangedForTest"))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"));
        mvc.perform(post("/api/v1/me/password").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                    "currentPassword", "TemporaryForTest", "newPassword", "ChangedForTest"))))
            .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").header("Authorization", auth)).andExpect(status().isUnauthorized());
        phonePasswordLogin(phone, "ChangedForTest")
            .andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(false));
    }

    /**
     * 手机号开户的账号只有随机占位哈希，hasPassword 必须是 false；
     * 验证绑定手机号后可以首次设置密码，随后可用绑定手机号和密码登录，旧用户名入口仍可用。
     */
    @Test
    void phoneAccountSetsPasswordAfterSmsVerificationThenCanLoginWithPassword() throws Exception {
        String phone = uniquePhone();
        JsonNode session = loginByPhone(phone, demoCode(sendCode(phone, "LOGIN")));
        String token = session.get("accessToken").asText();
        String username = session.get("username").asText();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasPassword").value(false));

        phonePasswordLogin(phone, "BrandNew123").andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));

        // 号码来自账号本身，请求体为空：不能借这个接口给任意号码发短信
        JsonNode sent = body(mvc.perform(post("/api/v1/me/password/code")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andReturn());

        mvc.perform(post("/api/v1/me/password/set").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", demoCode(sent), "newPassword", "BrandNew123"))))
            .andExpect(status().isNoContent());

        // 设置密码会推进 sessionVersion：旧令牌按既有策略失效
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "BrandNew123"))))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "BrandNew123"))))
            .andExpect(status().isUnauthorized());
        JsonNode phoneRelogin = body(phonePasswordLogin("+86 " + phone, "BrandNew123")
            .andExpect(status().isOk()).andReturn());
        assertEquals(session.get("userId").asText(), phoneRelogin.get("userId").asText());
        phonePasswordLogin(phone, "wrong-password").andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"));
        phonePasswordLogin(uniquePhone(), "BrandNew123").andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        phonePasswordLogin("123", "BrandNew123").andExpect(status().isBadRequest());
        String fresh = phoneRelogin.get("accessToken").asText();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + fresh))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasPassword").value(true));

        // 已有密码后不能重复走「首次设置」，只能改密
        mvc.perform(post("/api/v1/me/password/code").header("Authorization", "Bearer " + fresh))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PASSWORD_ALREADY_SET"));
    }

    @Test
    void setPasswordRejectsWrongCodeAndLeavesPasswordUnset() throws Exception {
        String token = phoneToken();
        String code = demoCode(body(mvc.perform(post("/api/v1/me/password/code").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andReturn()));

        mvc.perform(post("/api/v1/me/password/set").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", wrongCode(code), "newPassword", "BrandNew123"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasPassword").value(false));
    }

    /* --------------------------------- 辅助方法 -------------------------------- */

    private String demoCode(JsonNode response) {
        String code = response.path("demoCode").asText();
        assertTrue(code.matches("[0-9]{6}"), "演示验证码应为六位数字");
        return code;
    }

    private String wrongCode(String code) {
        return "000000".equals(code) ? "000001" : "000000";
    }

    @Test
    @SqlMergeMode(SqlMergeMode.MergeMode.MERGE)
    @Sql("/db/migration/V47__password_reset_grants.sql")
    void passwordResetVerifiesExistingPhoneAndConsumesTicketOnce() throws Exception {
        String unknown = uniquePhone();
        long before = userCount();
        resetRequest("/code", Map.of("phone", unknown)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PASSWORD_RESET_ACCOUNT_UNAVAILABLE"));
        resetRequest("/verify", Map.of("phone", unknown, "code", "123456")).andExpect(status().isBadRequest());
        assertEquals(before, userCount());
        mvc.perform(post("/api/v1/auth/sms/send").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", unknown, "scene", "RESET_PASSWORD"))))
            .andExpect(status().isBadRequest());

        String phone = uniquePhone();
        String loginCode = demoCode(sendCode(phone, "LOGIN"));
        JsonNode existing = loginByPhone(phone, loginCode);
        String userId = existing.get("userId").asText();
        assertEquals(1, adminUsers.resetPassword(userId, encoder.encode("PreviousPassword123")));
        String oldSession = body(phonePasswordLogin(phone, "PreviousPassword123")
            .andExpect(status().isOk()).andReturn()).get("accessToken").asText();
        resetRequest("/verify", Map.of("phone", phone, "code", loginCode)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("SMS_CODE_EXPIRED"));

        String expired = demoCode(body(resetRequest("/code", Map.of("phone", phone))
            .andExpect(status().isOk()).andReturn()));
        jdbc.update("UPDATE sms_verification_codes SET expires_at=? WHERE user_id=? AND scene='RESET_PASSWORD'",
            LocalDateTime.now().minusMinutes(1), userId);
        resetRequest("/verify", Map.of("phone", phone, "code", expired)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("SMS_CODE_EXPIRED"));

        String code = demoCode(body(resetRequest("/code", Map.of("phone", phone))
            .andExpect(status().isOk()).andReturn()));
        resetRequest("/verify", Map.of("phone", phone, "code", wrongCode(code))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));
        mvc.perform(post("/api/v1/auth/login/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", code))))
            .andExpect(status().isBadRequest());
        JsonNode verified = body(resetRequest("/verify", Map.of("phone", phone, "code", code))
            .andExpect(status().isOk()).andExpect(jsonPath("$.expiresIn").value(300)).andReturn());
        String ticket = verified.get("ticket").asText();
        resetRequest("/verify", Map.of("phone", phone, "code", code)).andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_grants WHERE token_hash=?",
            Integer.class, ticket));
        resetRequest("/complete", Map.of("ticket", ticket, "newPassword", "NewPassword123",
            "confirmPassword", "OtherPassword123")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PASSWORD_CONFIRM_MISMATCH"));
        Map<String, String> complete = Map.of("ticket", ticket, "newPassword", "NewPassword123",
            "confirmPassword", "NewPassword123");
        resetRequest("/complete", complete).andExpect(status().isNoContent());
        resetRequest("/complete", complete).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PASSWORD_RESET_TICKET_INVALID"));
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + oldSession))
            .andExpect(status().isUnauthorized());
        phonePasswordLogin(phone, "PreviousPassword123").andExpect(status().isUnauthorized());
        phonePasswordLogin(phone, "NewPassword123").andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(userId))
            .andExpect(jsonPath("$.mustChangePassword").value(false));

        String codeForExpiredTicket = demoCode(body(resetRequest("/code", Map.of("phone", phone))
            .andExpect(status().isOk()).andReturn()));
        String expiredTicket = body(resetRequest("/verify", Map.of("phone", phone, "code", codeForExpiredTicket))
            .andExpect(status().isOk()).andReturn()).path("ticket").asText();
        jdbc.update("UPDATE password_reset_grants SET expires_at=? WHERE user_id=?", LocalDateTime.now().minusMinutes(1), userId);
        resetRequest("/complete", Map.of("ticket", expiredTicket, "newPassword", "OtherPassword123",
            "confirmPassword", "OtherPassword123")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PASSWORD_RESET_TICKET_INVALID"));
        assertEquals(before + 1, userCount());
    }

    private org.springframework.test.web.servlet.ResultActions resetRequest(String path, Map<String, String> fields)
        throws Exception {
        return mvc.perform(post("/api/v1/auth/password-reset" + path).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(fields)));
    }

    @Test
    void inAccountLinkRequiresPhoneVerificationForPasswordSessionsAndProtectsBothAccounts() throws Exception {
        String phoneA = uniquePhone();
        String phoneB = uniquePhone();
        JsonNode accountA = loginByPhone(phoneA, demoCode(sendCode(phoneA, "LOGIN")));
        JsonNode accountB = loginByPhone(phoneB, demoCode(sendCode(phoneB, "LOGIN")));
        String idA = accountA.path("userId").asText();
        adminUsers.resetPassword(idA, encoder.encode("TemporaryBindPassword123"));
        // 设置普通密码并更新会话版本，旧会话随后应被拒绝。
        jdbc.update("UPDATE users SET must_change_password=FALSE WHERE id=?", idA);
        String tokenA = body(phonePasswordLogin(phoneA, "TemporaryBindPassword123")
            .andExpect(status().isOk()).andReturn()).path("accessToken").asText();
        String tokenB = accountB.path("accessToken").asText();
        String device = "account-link-" + System.nanoTime();
        Map<String, String> claim = Map.of("code", "wx-code-test", "deviceId", device);
        accountLink(null, claim).andExpect(status().isUnauthorized());
        accountLink(accountA.path("accessToken").asText(), claim).andExpect(status().isUnauthorized());
        accountLink(tokenA, claim).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("WECHAT_PHONE_VERIFICATION_REQUIRED"));

        JsonNode sent = body(mvc.perform(post("/api/v1/me/wechat/bind/code")
                .header("Authorization", "Bearer " + tokenA))
            .andExpect(status().isOk()).andReturn());
        assertEquals(com.example.medremind.service.PhoneNumbers.mask(phoneA), sent.path("phoneMasked").asText());
        String code = demoCode(sent);
        accountLink(tokenA, Map.of("code", "wx-invalid-sms", "deviceId", device, "smsCode", wrongCode(code)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SMS_CODE_MISMATCH"));
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM sms_verification_codes WHERE user_id=? AND scene='WECHAT_ACCOUNT_LINK'",
            Integer.class, idA));

        org.mockito.Mockito.doThrow(new com.example.medremind.exception.BusinessException("WECHAT_UNAVAILABLE",
            "微信服务暂时不可用，请稍后重试", org.springframework.http.HttpStatus.BAD_GATEWAY))
            .when(wechatProvider).code2session("wx-provider-failure", device);
        accountLink(tokenA, Map.of("code", "wx-provider-failure", "deviceId", device, "smsCode", code))
            .andExpect(status().isBadGateway());
        assertThat(wechatLogin(device).path("bound").asBoolean()).isFalse();

        accountLink(tokenA, Map.of("code", "wx-confirm", "deviceId", device, "smsCode", code))
            .andExpect(status().isOk()).andExpect(jsonPath("$.bound").value(true));
        accountLink(tokenA, Map.of("code", "wx-retry", "deviceId", device)).andExpect(status().isOk());
        accountLink(tokenA, Map.of("code", "wx-switch", "deviceId", device + "-other"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PHONE_BOUND_TO_OTHER_WECHAT"));
        accountLink(tokenB, claim)
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WECHAT_BOUND_TO_OTHER_PHONE"));
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + tokenA))
            .andExpect(status().isOk()).andExpect(jsonPath("$.wechatBound").value(true));
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + tokenB))
            .andExpect(status().isOk()).andExpect(jsonPath("$.wechatBound").value(false));
        assertEquals(idA, wechatLogin(device).at("/session/userId").asText());
        assertEquals(2, userCount());
    }

    @Test
    void expiredTokenIsRejectedAndConcurrentLinksCannotShareAnOpenid() throws Exception {
        String phoneA = uniquePhone();
        String phoneB = uniquePhone();
        JsonNode accountA = loginByPhone(phoneA, demoCode(sendCode(phoneA, "LOGIN")));
        JsonNode accountB = loginByPhone(phoneB, demoCode(sendCode(phoneB, "LOGIN")));
        String idA = accountA.path("userId").asText();
        String idB = accountB.path("userId").asText();
        String tokenA = accountA.path("accessToken").asText();
        String tokenB = accountB.path("accessToken").asText();
        String device = "concurrent-" + System.nanoTime();
        var expiredIssuer = new com.example.medremind.security.JwtService(signingKey, -60);
        String expired = expiredIssuer.createAfterPhoneVerification(users.findById(idA).orElseThrow());
        accountLink(expired, Map.of("code", "wx-expired", "deviceId", device)).andExpect(status().isUnauthorized());

        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var first = pool.submit(() -> {
                start.await();
                return accountLink(tokenA, Map.of("code", "wx-one", "deviceId", device)).andReturn().getResponse().getStatus();
            });
            var second = pool.submit(() -> {
                start.await();
                return accountLink(tokenB, Map.of("code", "wx-two", "deviceId", device)).andReturn().getResponse().getStatus();
            });
            start.countDown();
            int firstStatus = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            int secondStatus = second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(java.util.List.of(firstStatus, secondStatus)).containsExactlyInAnyOrder(200, 409);
            assertEquals(firstStatus == 200 ? idA : idB, wechatLogin(device).at("/session/userId").asText());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE wechat_openid IS NOT NULL", Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    private org.springframework.test.web.servlet.ResultActions accountLink(String token, Map<String, String> payload)
        throws Exception {
        var request = post("/api/v1/me/wechat/bind").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(payload));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return mvc.perform(request);
    }

    private org.springframework.test.web.servlet.ResultActions phonePasswordLogin(String phone, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login/phone/password").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("phone", phone, "password", password))));
    }

    private String phoneToken() throws Exception {
        String phone = uniquePhone();
        return loginByPhone(phone, demoCode(sendCode(phone, "LOGIN"))).get("accessToken").asText();
    }

    private JsonNode sendCode(String phone, String scene) throws Exception {
        return body(mvc.perform(post("/api/v1/auth/sms/send").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "scene", scene))))
            .andExpect(status().isOk()).andReturn());
    }

    private JsonNode loginByPhone(String phone, String code) throws Exception {
        JsonNode result=beginPhone(phone,code);
        return "NEED_BIRTH".equals(result.path("state").asText()) ? complete(result,30) : result;
    }

    private JsonNode complete(JsonNode step,int age) throws Exception {
        return body(finish(step,age,"").andExpect(status().isOk()).andReturn());
    }

    private org.springframework.test.web.servlet.ResultActions finish(JsonNode step,int age,String guardian) throws Exception {
        return mvc.perform(post("/api/v1/auth/registration/complete").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("ticket",step.path("ticket").asText(),"birthDate",
                java.time.LocalDate.now().minusYears(age).toString(),"guardianPhone",guardian))));
    }

    private JsonNode beginPhone(String phone, String code) throws Exception {
        return body(mvc.perform(post("/api/v1/auth/login/phone").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("phone", phone, "code", code))))
            .andExpect(status().isOk()).andReturn());
    }

    private JsonNode wechatLogin(String deviceId) throws Exception {
        return body(mvc.perform(post("/api/v1/auth/wechat/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", "wx-code-" + deviceId, "deviceId", deviceId))))
            .andExpect(status().isOk()).andReturn());
    }

    private JsonNode submitRealName(String token, String name, String idCard) throws Exception {
        return body(mvc.perform(post("/api/v1/me/real-name").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("realName", name, "idCardNo", idCard))))
            .andExpect(status().isOk()).andReturn());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private int userCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        return count == null ? 0 : count;
    }

    private static String uniquePhone() {
        long value = Math.abs(System.nanoTime() % 100_000_000L);
        return "139" + String.format("%08d", value);
    }
    private JsonNode registration(String phone) throws Exception {
        JsonNode step=beginPhone(phone,demoCode(sendCode(phone,"LOGIN")));
        assertEquals("NEED_BIRTH",step.path("state").asText());
        assertThat(step.hasNonNull("accessToken")).isFalse();
        return step;
    }
    private String bearer(JsonNode user) { return "Bearer "+user.get("accessToken").asText(); }
    private JsonNode view(JsonNode user,String url) throws Exception {
        return body(mvc.perform(get("/api/v1/me/"+url).header("Authorization",bearer(user)))
            .andExpect(status().isOk()).andReturn());
    }
    private org.springframework.test.web.servlet.ResultActions send(JsonNode user,String url,Object data) throws Exception {
        return mvc.perform(post("/api/v1/"+url).header("Authorization",bearer(user))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(data)));
    }
    private org.springframework.test.web.servlet.ResultActions decide(JsonNode user,String id,String action) throws Exception {
        return send(user,"me/guardian-consents/"+id,Map.of("action",action,"relationshipConfirmed",true,"noticeAccepted",true));
    }

    @Test void productionWithoutTrustedProofDoesNotAcceptSelfDeclaredBirth(@Autowired CryptoService crypto) {
        var guard=org.mockito.Mockito.mock(DemoModeGuard.class);
        org.mockito.Mockito.when(guard.isProduction()).thenReturn(true);
        var identity=org.mockito.Mockito.mock(RealNameProvider.class);
        var production=new AgeRegistrationService(jdbc,users,crypto,null,identity,null,null,
            guard,java.util.Optional.empty(),"prod",80);
        var step=production.begin(uniquePhone(),null);
        assertThat(step.demo()).isFalse();
        assertThat(step.verificationReady()).isFalse();
        var input=new AgeRegistrationService.Input(step.ticket(),"1990-01-01",null,null,null,true,false);
        BusinessException ex=org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,()->production.advance(input));
        assertEquals("VERIFICATION_REQUIRED",ex.getCode());
        assertThat(input.toString()).doesNotContain(step.ticket());
        assertThat(step.toString()).doesNotContain(step.ticket());
        assertEquals(0,userCount());
    }

    @Test void sameApplicantMayWithdrawAndOnlyTheNewGuardianCanApprove() throws Exception {
        String firstPhone=uniquePhone(),secondPhone=uniquePhone();
        var first=complete(registration(firstPhone),41);
        var second=complete(registration(secondPhone),38);
        var step=registration(uniquePhone());
        complete(step,9);
        finish(step,9,firstPhone).andExpect(status().isOk());
        String id=view(first,"guardian-consents").get(0).get("id").asText();
        mvc.perform(post("/api/v1/auth/registration/complete").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("ticket",step.get("ticket"),
                "birthDate",java.time.LocalDate.now().minusYears(9).toString(),"withdraw",true))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("WITHDRAWN"));
        decide(first,id,"APPROVE").andExpect(status().isBadRequest());
        finish(step,9,secondPhone).andExpect(status().isOk());
        String newId=view(second,"guardian-consents").get(0).get("id").asText();
        decide(first,newId,"APPROVE").andExpect(status().isForbidden());
        decide(second,newId,"APPROVE").andExpect(status().isOk());
        assertEquals(2,userCount());
        assertTrue(complete(step,9).hasNonNull("accessToken"));
        assertEquals(3,userCount());
        assertEquals("ACTIVE",view(second,"guardian-consents").get(0).get("state").asText());
    }

    @Test void ticketCannotBypassAgeOrChangeBirthday() throws Exception {
        String phone=uniquePhone();
        var step=registration(phone);
        mvc.perform(post("/api/v1/auth/registration/complete").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("ticket",step.get("ticket"),"birthDate","2025-02-29"))))
            .andExpect(status().isBadRequest());
        assertEquals("UNDER_8",complete(step,7).get("state").asText());
        finish(step,28,"").andExpect(status().isForbidden());
        var rotated=registration(phone);
        finish(step,7,"").andExpect(status().isBadRequest());
        finish(rotated,30,"").andExpect(status().isForbidden());
        jdbc.update("UPDATE registration_sessions SET expires_at=CURRENT_TIMESTAMP");
        finish(rotated,7,"").andExpect(status().isBadRequest());
        assertEquals(0,userCount());
    }

    @Test void ageBoundariesAndOneTimeSeniorGuidance() throws Exception {
        for(int age:new int[]{14,17,18,35,79,80}) {
            var step=registration(uniquePhone());
            var member=complete(step,age);
            finish(step,age,"").andExpect(status().isBadRequest());
            var result=view(member,"age");
            String kind=age<18?"TEEN":age>=80?"SENIOR":"ADULT";
            assertEquals(kind,result.path("kind").asText());
            assertEquals(age<18||age>=80,result.hasNonNull("prompt"));
            send(member,"me/age/acknowledge",Map.of()).andExpect(status().isOk());
            assertThat(view(member,"age").hasNonNull("prompt")).isFalse();
        }
        assertEquals(6,userCount());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM guardian_consents",Integer.class));
    }

    @Test void approvalIsSeparateFromCareAndWithdrawalProtectsChild() throws Exception {
        String phone=uniquePhone(), parent=uniquePhone();
        var step=registration(phone);
        assertEquals("GUARDIAN_REQUIRED",complete(step,8).path("state").asText());
        finish(step,8,phone).andExpect(status().isForbidden());
        for(int i=0;i<2;i++) finish(step,8,parent).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("PENDING"));
        assertEquals(0,userCount());
        var guardian=complete(registration(parent),35);
        var list=view(guardian,"guardian-consents");
        assertEquals(1,list.size());
        String id=list.get(0).get("id").asText();
        String notification=jdbc.queryForObject("SELECT id FROM user_notifications WHERE user_id=? AND link='/guardian-consents'",
            String.class,guardian.get("userId").asText());
        send(guardian,"notifications/delete",Map.of("ids",java.util.List.of(notification))).andExpect(status().isOk());
        assertEquals("PENDING",view(guardian,"guardian-consents").get(0).path("state").asText());
        var stranger=complete(registration(uniquePhone()),50);
        decide(stranger,id,"APPROVE").andExpect(status().isForbidden());
        send(guardian,"me/guardian-consents/"+id,Map.of("action","APPROVE")).andExpect(status().isBadRequest());
        for(int i=0;i<2;i++) decide(guardian,id,"APPROVE").andExpect(status().isOk());
        assertEquals(2,userCount());
        var child=complete(registration(phone),8);
        assertEquals("ACTIVE",view(child,"age").get("state").asText());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM family_relations",Integer.class));
        decide(guardian,id,"WITHDRAW").andExpect(status().isOk());
        assertEquals("GUARDIAN_REQUIRED",view(child,"age").get("state").asText());
        send(child,"family/care-requests",Map.of()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AGE_PROTECTION"));
        assertEquals(3,userCount());
    }

    @Test void deniedExpiredAndResubmittedAtThirteen() throws Exception {
        var step=registration(uniquePhone());
        String parent=uniquePhone(),minor=uniquePhone();
        var guardian=complete(registration(parent),28);
        complete(registration(minor),17);
        finish(step,13,minor).andExpect(status().isForbidden());
        finish(step,13,parent).andExpect(status().isOk());
        var id=view(guardian,"guardian-consents").get(0).get("id").asText();
        decide(guardian,id,"REFUSE").andExpect(status().isOk());
        assertEquals("REFUSED",complete(step,13).get("state").asText());
        finish(step,13,parent).andExpect(status().isOk());
        jdbc.update("UPDATE guardian_consents SET expires_at=CURRENT_TIMESTAMP WHERE state='PENDING'");
        assertEquals("EXPIRED",complete(step,13).get("state").asText());
        finish(step,13,parent).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("PENDING"));
        assertEquals(3,view(guardian,"guardian-consents").size());
        assertEquals(2,userCount());
    }

    @Test void legacyAccountKeepsAccessButMustVerifyBeforeWriting() throws Exception {
        String phone=uniquePhone();
        var first=complete(registration(phone),32);
        String id=first.path("userId").asText();
        jdbc.update("UPDATE users SET account_birth=NULL,birth_basis=NULL WHERE id=?",id);
        var user=beginPhone(phone,demoCode(sendCode(phone,"LOGIN")));
        assertEquals(id,user.get("userId").asText());
        assertEquals("UNKNOWN",view(user,"age").path("kind").asText());
        send(user,"medication-profiles",Map.of()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AGE_PROTECTION"));
        send(user,"me/age",Map.of("birthDate",java.time.LocalDate.now().minusYears(13).toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("GUARDIAN_REQUIRED"));
        send(user,"me/age",Map.of("birthDate","1990-01-01")).andExpect(status().isForbidden());
        for(int age:new int[]{14,18,80}) {
            jdbc.update("UPDATE users SET account_birth=? WHERE id=?",new com.example.medremind.service.CryptoService("")
                .encrypt(java.time.LocalDate.now().minusYears(age).toString()),id);
            assertEquals(age==14?"TEEN":age==18?"ADULT":"SENIOR",view(user,"age").get("kind").asText());
        }
        assertEquals(1,userCount());
    }
}
