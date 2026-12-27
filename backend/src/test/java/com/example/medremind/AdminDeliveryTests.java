package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理端提醒投递台账（含虚拟短信箱）：只读分页、渠道/状态/关键字筛选、枚举校验与管理员权限边界。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:admindelivery",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminDeliveryTests {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;

    User admin;
    User normal;
    User recipient;
    User other;

    String d1;
    String d2;
    String d3;
    String d4;
    String d5;

    @BeforeEach void setup() {
        for (String code : new String[]{"USER", "ADMIN"}) {
            if (!roles.existsById(code)) roles.save(new Role(code, code));
        }
        admin = user("delivery_admin_", "投递管理员", "ADMIN");
        normal = user("delivery_user_", "普通用户", "USER");
        recipient = user("delivery_recipient_", "张阿姨", "USER");
        other = user("delivery_other_", "李叔叔", "USER");

        jdbc.update("DELETE FROM reminder_deliveries");
        // 五条覆盖四个渠道与不同状态，创建时间递减：d4 最新、d5 最早
        d1 = delivery(recipient.getId(), "SMS_DEMO", "SIMULATED", 0,
            "用药提醒已到时间，请在消息中心查看。仅模拟，未发至手机。", LocalDateTime.of(2026, 12, 20, 8, 0));
        d2 = delivery(recipient.getId(), "WECHAT", "ACCEPTED", 1,
            "用药提醒已到时间，微信已受理，未确认送达", LocalDateTime.of(2026, 12, 21, 8, 0));
        d3 = delivery(recipient.getId(), "WECHAT", "SKIPPED", 0,
            "订阅已用完、取消或账号已变更", LocalDateTime.of(2026, 12, 22, 8, 0));
        d4 = delivery(recipient.getId(), "IN_APP", "CREATED", 0, null, LocalDateTime.of(2026, 12, 23, 8, 0));
        d5 = delivery(other.getId(), "SMS_DEMO", "SIMULATED", 0,
            "低库存预警，请在消息中心查看。仅模拟，未发至手机。", LocalDateTime.of(2026, 12, 19, 8, 0));
    }

    private User user(String prefix, String name, String role) {
        String id = UUID.randomUUID().toString();
        User u = new User(id, prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
            encoder.encode("ExistingSecret123"), name);
        u.addRole(roles.findById(role).orElseThrow());
        return users.saveAndFlush(u);
    }

    private String delivery(String userId, String channel, String st, int attempts, String note, LocalDateTime at) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO reminder_deliveries(id,user_id,task_id,channel,status,attempts,note,created_at,updated_at)
            VALUES(?,?,?,?,?,?,?,?,?)
            """, id, userId, UUID.randomUUID().toString(), channel, st, attempts, note,
            Timestamp.valueOf(at), Timestamp.valueOf(at.plusMinutes(1)));
        return id;
    }

    private String adminAuth() { return "Bearer " + jwt.create(admin); }
    private String userAuth() { return "Bearer " + jwt.create(normal); }

    @Test void adminListsDeliveriesNewestFirstWithPagination() throws Exception {
        mvc.perform(get("/api/v1/admin/deliveries?page=1&pageSize=2").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(5))
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(2))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].id").value(d4))
            .andExpect(jsonPath("$.items[1].id").value(d3))
            // 时间统一为无毫秒的 ISO 字符串，前端直接可读
            .andExpect(jsonPath("$.items[0].createdAt").value("2026-12-23T08:00:00"))
            .andExpect(jsonPath("$.items[1].updatedAt").value("2026-12-22T08:01:00"));

        // 最后一页只剩最早的一条
        mvc.perform(get("/api/v1/admin/deliveries?page=3&pageSize=2").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(5))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(d5));
    }

    @Test void virtualSmsBoxShowsOnlySimulatedSmsAndNeverLeaksPrivateColumns() throws Exception {
        mvc.perform(get("/api/v1/admin/deliveries?channel=SMS_DEMO&status=SIMULATED")
                .header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].id").value(d1))
            .andExpect(jsonPath("$.items[0].channel").value("SMS_DEMO"))
            .andExpect(jsonPath("$.items[0].status").value("SIMULATED"))
            .andExpect(jsonPath("$.items[0].attempts").value(0))
            .andExpect(jsonPath("$.items[0].recipientName").value("张阿姨"))
            .andExpect(jsonPath("$.items[0].note").value("用药提醒已到时间，请在消息中心查看。仅模拟，未发至手机。"))
            .andExpect(jsonPath("$.items[1].id").value(d5))
            .andExpect(jsonPath("$.items[1].recipientName").value("李叔叔"))
            // 台账只给排查送达所需的最小字段：不带用户 ID、订阅凭据、手机号或药品明细
            .andExpect(jsonPath("$.items[0].userId").doesNotExist())
            .andExpect(jsonPath("$.items[0].subscriptionId").doesNotExist())
            .andExpect(jsonPath("$.items[0].openid").doesNotExist())
            .andExpect(jsonPath("$.items[0].phone").doesNotExist())
            .andExpect(jsonPath("$.items[0].taskId").doesNotExist())
            .andExpect(jsonPath("$.items[0].profileId").doesNotExist());
    }

    @Test void filtersCombineStatusChannelAndKeyword() throws Exception {
        // 只看被跳过的那条，能直接看到跳过原因
        mvc.perform(get("/api/v1/admin/deliveries?channel=WECHAT&status=SKIPPED")
                .header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(d3))
            .andExpect(jsonPath("$.items[0].note").value("订阅已用完、取消或账号已变更"));

        // 关键字可匹配接收人显示名
        mvc.perform(get("/api/v1/admin/deliveries?keyword=李叔叔").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(d5));

        // 也可匹配投递备注
        mvc.perform(get("/api/v1/admin/deliveries?keyword=微信已受理").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(d2));

        // LIKE 通配符按字面处理，不作为“查全部”的后门
        mvc.perform(get("/api/v1/admin/deliveries?keyword=%25").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(0));

        // 空参数等同于不过滤
        mvc.perform(get("/api/v1/admin/deliveries?channel=&status=&keyword=").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(5));
    }

    @Test void pageSizeIsCappedAndInvalidEnumsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/admin/deliveries?page=0&pageSize=999").header("Authorization", adminAuth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(100));

        mvc.perform(get("/api/v1/admin/deliveries?channel=EMAIL").header("Authorization", adminAuth()))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/deliveries?status=SENT_TO_USER").header("Authorization", adminAuth()))
            .andExpect(status().isBadRequest());
    }

    @Test void onlyAdminCanReadDeliveryLedger() throws Exception {
        mvc.perform(get("/api/v1/admin/deliveries")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/deliveries").header("Authorization", userAuth()))
            .andExpect(status().isForbidden());
        // 只读接口不写审计日志，避免打开页面就污染操作留痕
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reminder_deliveries", Integer.class)).isEqualTo(5);
    }
}