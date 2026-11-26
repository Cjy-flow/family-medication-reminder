package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 医生资质申请的身份互斥回归测试。
 *
 * 验的是那条规则本身：普通医生（开医嘱）与审核医生（审医嘱）只能二选一，
 * 一份申请在审核中或已通过时不能提交另一份，只有被驳回后才能换方向。
 *
 * 刻意走 HTTP 而不是直接调 service：这条规则必须是接口层面的边界，
 * 只在前端把选项锁住等于没锁——换个请求就能绕过去。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:doctorapply;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class DoctorApplicationTests {

    private static final String INSTITUTION = "测试市第一社区医院";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;

    private String applicantToken;
    private String applicantId;
    private String adminToken;

    @BeforeEach
    void prepareAccounts() throws Exception {
        ensureRole("USER", "普通用户");
        ensureRole("DOCTOR", "医生");
        ensureRole("ADMIN", "管理员");

        jdbc.update("INSERT INTO medical_institutions (id, name, institution_code, status) VALUES (?,?,?,?)",
            UUID.randomUUID().toString(), INSTITUTION, "TEST-INST-" + System.nanoTime(), "ACTIVE");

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
        applicantId = json.readTree(registered).get("userId").asText();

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

    @Test
    void cannotSwitchIdentityUntilRejected() throws Exception {
        // 1. 以普通医生身份提交，进入待审
        apply("DOCTOR")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.applyRole").value("DOCTOR"));

        String doctorId = jdbc.queryForObject(
            "SELECT id FROM doctor_profiles WHERE user_id = ?", String.class, applicantId);

        // 已移除的角色不能通过直接调用接口重新申请。
        apply("REVIEW_DOCTOR")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_APPLY_ROLE"));

        // 3. 管理员驳回后，这份申请结束，可以换方向
        mvc.perform(post("/api/v1/admin/doctor-reviews/" + doctorId + "/reject")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"comment\":\"执业资料不完整\"}"))
            .andExpect(status().isOk());

        // 驳回后申请人自己必须能看到这句理由：消息点进去就是这一页
        mvc.perform(get("/api/v1/doctor/profile").header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("REJECTED"))
            .andExpect(jsonPath("$.reviewComment").value("执业资料不完整"))
            // 驳回的是这份申请，不是申请人选的医院：机构绑定不能被写成 REJECTED
            .andExpect(jsonPath("$.institutions[0].status").value("PENDING"));

        apply("DOCTOR")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.applyRole").value("DOCTOR"));

        /*
         * 3b. 二次申请进入待审后：
         * - 管理员看到的是完整证号（审核要核对证号本身，掩码核对不了）；
         * - 上一次的驳回意见不得跟着新申请出现，否则等于给这份申请先盖了个戳；
         * - 申请人自己看到的同样是"还没有结论"，而不是旧的驳回理由。
         */
        mvc.perform(get("/api/v1/admin/doctor-reviews?status=PENDING")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].credentialNumber").value("110100199001011234"))
            .andExpect(jsonPath("$[0].credentialNumberMasked").value("****1234"))
            .andExpect(jsonPath("$[0].comment").doesNotExist())
            .andExpect(jsonPath("$[0].reviewedAt").doesNotExist());

        mvc.perform(get("/api/v1/doctor/profile").header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.reviewComment").doesNotExist());

        // 4. 通过审核：资质状态与账号角色都要落到"审核医生"
        mvc.perform(post("/api/v1/admin/doctor-reviews/" + doctorId + "/approve")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"comment\":\"资料齐全\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(jsonPath("$.applyRole").value("DOCTOR"));

        User applicant = users.findById(applicantId).orElseThrow();
        assertTrue(applicant.getRoles().stream().anyMatch(role -> "DOCTOR".equals(role.getCode())),
            "审核通过后应把 REVIEW_DOCTOR 角色授予账号");

        // 5. 已是审核医生后，反过来申请普通医生同样被拒绝
        apply("DOCTOR")
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DOCTOR_ALREADY_APPROVED"));

        // 6. 档案接口如实反映身份与绑定机构
        mvc.perform(get("/api/v1/doctor/profile").header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(jsonPath("$.applyRole").value("DOCTOR"))
            .andExpect(jsonPath("$.institutions[0].institutionName").value(INSTITUTION))
            .andExpect(jsonPath("$.institutions[0].status").value("APPROVED"));

        // 7. 驳回与通过各留一条站内消息，未读数随阅读归零
        String inbox = mvc.perform(get("/api/v1/notifications").header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(2))
            .andReturn().getResponse().getContentAsString();
        JsonNode items = json.readTree(inbox).get("items");
        JsonNode approvedItem = null;
        JsonNode rejectedItem = null;
        for (JsonNode item : items) {
            String title = item.get("title").asText();
            if ("医生资质审核通过".equals(title)) approvedItem = item;
            if ("医生资质审核未通过".equals(title)) rejectedItem = item;
        }
        // 两条消息可能落在同一秒，顺序不固定：按标题找，而不是赌谁排在第一条
        assertNotNull(approvedItem, "通过审核后应产生一条站内消息");
        assertEquals("DOCTOR_REVIEW", approvedItem.get("category").asText());
        assertEquals("/doctor/profile", approvedItem.get("link").asText());
        assertFalse(approvedItem.get("read").asBoolean());

        // 驳回消息落在申请页：那一页才是"看理由 + 改资料重交"的地方；
        // 落到资质详情页只会让人看到已驳回的结果，还得再点一次才能改
        assertNotNull(rejectedItem, "驳回后应产生一条站内消息");
        assertEquals("/doctor/apply", rejectedItem.get("link").asText());

        mvc.perform(post("/api/v1/notifications/" + approvedItem.get("id").asText() + "/read")
                .header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(1));

        mvc.perform(post("/api/v1/notifications/read-all")
                .header("Authorization", "Bearer " + applicantToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(0));
    }

    /** 同一个身份的重复提交仍然允许（改资料再交一次），不属于互斥规则的管辖范围 */
    @Test
    void resubmittingSameIdentityIsAllowed() throws Exception {
        apply("DOCTOR").andExpect(status().isCreated());
        apply("DOCTOR")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("PENDING"));
    }

    private org.springframework.test.web.servlet.ResultActions apply(String applyRole) throws Exception {
        return mvc.perform(post("/api/v1/doctor/applications")
            .header("Authorization", "Bearer " + applicantToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of(
                "applyRole", applyRole,
                "realName", "测试医生",
                "department", "全科医学科",
                "title", "主治医师",
                "credentialNumber", "110100199001011234",
                "institutionName", INSTITUTION))));
    }

    private void ensureRole(String code, String name) {
        if (!roles.existsById(code)) roles.save(new Role(code, name));
    }
}
