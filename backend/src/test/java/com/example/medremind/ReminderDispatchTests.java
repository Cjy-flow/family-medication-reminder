package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.ReminderDispatch;
import com.example.medremind.service.SmsGateway;
import com.example.medremind.service.WeChatReminderClient;
import com.example.medremind.service.WeChatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提醒投递核心分支：模拟短信入队与去重、微信订阅额度、发送成功/被拒/结果未知、
 * 发送前复核（暂停、已打卡、取消订阅、超时、授权撤销）以及卡在 SENDING 的收尾。
 *
 * 全部直接调用 ReminderDispatch 的公开入口，不启动 Quartz、不发真实网络请求。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:reminderdispatch;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false"
})
@Sql("/isolation-schema.sql")
class ReminderDispatchTests {

    private static final String TEMPLATE = "tpl-dose";

    @Autowired JdbcTemplate jdbc;
    @Autowired ReminderDispatch dispatch;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @MockitoBean WeChatReminderClient client;
    @MockitoBean WeChatService wechat;
    @MockitoBean SmsGateway sms;

    User owner;
    String profileId;
    String medicineId;
    String planId;
    String taskId;

    @BeforeEach
    void prepare() {
        when(client.templateId()).thenReturn(TEMPLATE);
        when(client.send(anyString(), anyString(), any())).thenReturn(0);
        when(wechat.realConfigured()).thenReturn(true);
        for (String table : List.of("reminder_deliveries", "profile_medicines", "low_stock_latches",
            "reminder_alerts", "medication_records", "reminder_tasks", "user_notifications",
            "user_reminder_channels", "care_authorizations", "family_relations",
            "medication_plans", "medication_profiles", "medicine_categories", "medicines")) {
            jdbc.update("DELETE FROM " + table);
        }
        if (!roles.existsById("USER")) roles.save(new Role("USER", "USER"));
        owner = user("投递测试用户");
        profileId = profile(owner.getId());
        String category = UUID.randomUUID().toString();
        medicineId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("""
            INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by)
            VALUES(?,?,?,?,1,'PUBLISHED',?)
            """, medicineId, "投递测试药", "投递测试药", category, owner.getId());
        planId = plan();
        taskId = task(planId, LocalDateTime.now().plusMinutes(5), "PENDING");
    }

    /* ------------------------------ 造数与断言辅助 ------------------------------ */

    private User user(String name) {
        String id = UUID.randomUUID().toString();
        User u = new User(id, "dispatch_" + id.substring(0, 8), encoder.encode("TestPassword123"), name);
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private String profile(String ownerId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,display_name,status)
            VALUES(?,?,?,?,'SELF',?,'ACTIVE')
            """, id, ownerId, ownerId, ownerId, "虚构用药档案");
        return id;
    }

    private String plan() {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,paused_at,care_pending)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,NULL,0)
            """, id, profileId, medicineId, owner.getId());
        return id;
    }

    private String task(String plan, LocalDateTime scheduledAt, String status) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,?)",
            id, plan, Timestamp.valueOf(scheduledAt), status);
        return id;
    }

    /** 写入订阅渠道行：credits>0 时才带订阅凭据，openid=null 表示未绑定订阅 OpenID。 */
    private void channel(String userId, int credits, String openid) {
        jdbc.update("DELETE FROM user_reminder_channels WHERE user_id=?", userId);
        jdbc.update("""
            INSERT INTO user_reminder_channels(user_id,subscribe_credits,subscription_id,subscribe_openid,subscribe_template,
                                                dose_warning_enabled,care_alerts_enabled)
            VALUES(?,?,?,?,?,TRUE,TRUE)
            """, userId, credits, openid == null ? null : UUID.randomUUID().toString(), openid,
            openid == null ? null : TEMPLATE);
    }

    private Map<String, Object> delivery(String userId, String channel) {
        return jdbc.queryForMap("""
            SELECT status,attempts,note,subscription_id,profile_id,task_id,alert_id,created_at,updated_at
              FROM reminder_deliveries WHERE user_id=? AND channel=?
            """, userId, channel);
    }

    private List<Map<String, Object>> deliveries(String channel) {
        return jdbc.queryForList("SELECT * FROM reminder_deliveries WHERE channel=? ORDER BY created_at,id", channel);
    }

    private int credits(String userId) {
        Integer n = jdbc.queryForObject("SELECT subscribe_credits FROM user_reminder_channels WHERE user_id=?",
            Integer.class, userId);
        return n == null ? 0 : n;
    }

    /* ------------------------------ 模拟短信与入队 ------------------------------ */

    @Test
    void simulatedSmsIsRecordedOnceAsVirtualDelivery() {
        channel(owner.getId(), 0, null);

        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");

        assertEquals(1, deliveries("SMS_DEMO").size());
        Map<String, Object> row = delivery(owner.getId(), "SMS_DEMO");
        assertEquals("SIMULATED", row.get("status"));
        assertEquals(0, ((Number) row.get("attempts")).intValue());
        assertTrue(String.valueOf(row.get("note")).contains("用药提醒已到时间"));
        assertTrue(String.valueOf(row.get("note")).contains("仅模拟，未发至手机"));
        assertEquals(taskId, row.get("task_id"));
        assertEquals(profileId, row.get("profile_id"));

        // 没有额度就没有微信行，刷新也不会有任何外发
        assertEquals(0, deliveries("WECHAT").size());
        dispatch.flushWeChat();
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void wechatEnqueuesOnceWithCreditsAndAcceptedSendConsumesExactlyOneCredit() {
        channel(owner.getId(), 2, "openid-owner");

        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");

        assertEquals(1, deliveries("WECHAT").size());
        Map<String, Object> pending = delivery(owner.getId(), "WECHAT");
        assertEquals("PENDING", pending.get("status"));
        assertEquals(0, ((Number) pending.get("attempts")).intValue());
        assertEquals("用药提醒已到时间", pending.get("note"));
        assertNotNull(pending.get("subscription_id"));
        assertEquals(2, credits(owner.getId()));

        dispatch.flushWeChat();

        Map<String, Object> accepted = delivery(owner.getId(), "WECHAT");
        assertEquals("ACCEPTED", accepted.get("status"));
        assertEquals(1, ((Number) accepted.get("attempts")).intValue());
        assertEquals("用药提醒已到时间，微信已受理，未确认送达", accepted.get("note"));
        assertEquals(1, credits(owner.getId()));
        verify(client, times(1)).send(eq("openid-owner"), eq("用药提醒已到时间"), any());
        // 同一次投递还应有站内可见的虚拟短信记录
        assertEquals("SIMULATED", delivery(owner.getId(), "SMS_DEMO").get("status"));

        // 终态不会被下一轮刷新再次扣额度或重复发送
        dispatch.flushWeChat();
        assertEquals("ACCEPTED", delivery(owner.getId(), "WECHAT").get("status"));
        assertEquals(1, credits(owner.getId()));
        verify(client, times(1)).send(anyString(), anyString(), any());
    }

    @Test
    void wechatRowIsNotCreatedWithoutTemplateCreditsOrSubscription() {
        // 模板未配置：只留虚拟短信
        when(client.templateId()).thenReturn("");
        channel(owner.getId(), 3, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        assertEquals(0, deliveries("WECHAT").size());
        assertEquals(1, deliveries("SMS_DEMO").size());

        // 模板恢复但额度为 0
        when(client.templateId()).thenReturn(TEMPLATE);
        channel(owner.getId(), 0, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        assertEquals(0, deliveries("WECHAT").size());

        // 有额度但订阅已取消（subscription_id / openid 为空）
        channel(owner.getId(), 2, null);
        String another = task(planId, LocalDateTime.now().plusMinutes(10), "PENDING");
        dispatch.enqueue(owner.getId(), profileId, another, null, "DUE");
        assertEquals(0, deliveries("WECHAT").size());
    }

    /* ------------------------------ 订阅与额度 ------------------------------ */

    @Test
    void subscribeStoresOpenidAndStacksCreditsOnlyForSameTemplate() {
        when(wechat.code2session(eq("code-1"), any())).thenReturn(new WeChatService.Session("openid-sub", null, false));

        dispatch.subscribe(owner, "code-1", TEMPLATE);

        Map<String, Object> first = jdbc.queryForMap("""
            SELECT subscription_id,subscribe_openid,subscribe_template,subscribe_credits
              FROM user_reminder_channels WHERE user_id=?
            """, owner.getId());
        String subscriptionId = (String) first.get("subscription_id");
        assertNotNull(subscriptionId);
        assertEquals("openid-sub", first.get("subscribe_openid"));
        assertEquals(TEMPLATE, first.get("subscribe_template"));
        assertEquals(1, ((Number) first.get("subscribe_credits")).intValue());

        // 同一模板再次授权：额度 +1，订阅 ID 不变
        dispatch.subscribe(owner, "code-1", TEMPLATE);
        Map<String, Object> second = jdbc.queryForMap("""
            SELECT subscription_id,subscribe_credits FROM user_reminder_channels WHERE user_id=?
            """, owner.getId());
        assertEquals(subscriptionId, second.get("subscription_id"));
        assertEquals(2, ((Number) second.get("subscribe_credits")).intValue());

        // describe 回给前端的额度和后端账本一致
        Map<String, Object> described = new HashMap<>();
        dispatch.describe(owner, described);
        assertEquals(true, described.get("simulatedSms"));
        assertEquals(TEMPLATE, described.get("wechatTemplate"));
        assertEquals(true, described.get("hasSubscription"));
        assertEquals(2, described.get("wechatCredits"));
    }

    @Test
    void subscribeRejectsMismatchedOrMockedWechatSessionsWithoutTouchingCredits() {
        when(wechat.code2session(eq("code-1"), any())).thenReturn(new WeChatService.Session("openid-sub", null, false));
        dispatch.subscribe(owner, "code-1", TEMPLATE);

        // 模板不一致
        BusinessException wrongTemplate = assertThrows(BusinessException.class,
            () -> dispatch.subscribe(owner, "code-1", "tpl-other"));
        assertEquals("SUBSCRIPTION_CONFIG", wrongTemplate.getCode());
        assertEquals(409, wrongTemplate.getStatus().value());

        // 真实微信未配置（开发环境的模拟会话不能写入订阅额度）
        when(wechat.realConfigured()).thenReturn(false);
        BusinessException notConfigured = assertThrows(BusinessException.class,
            () -> dispatch.subscribe(owner, "code-1", TEMPLATE));
        assertEquals("SUBSCRIPTION_CONFIG", notConfigured.getCode());
        when(wechat.realConfigured()).thenReturn(true);

        // 模拟 OpenID 被拒绝
        when(wechat.code2session(eq("code-mock"), any())).thenReturn(new WeChatService.Session("mock-openid", null, true));
        BusinessException mocked = assertThrows(BusinessException.class,
            () -> dispatch.subscribe(owner, "code-mock", TEMPLATE));
        assertEquals("SUBSCRIPTION_CONFLICT", mocked.getCode());

        // 同一账号换了一个微信 OpenID：拒绝，原订阅与额度保持不变
        when(wechat.code2session(eq("code-2"), any())).thenReturn(new WeChatService.Session("openid-other", null, false));
        BusinessException otherOpenid = assertThrows(BusinessException.class,
            () -> dispatch.subscribe(owner, "code-2", TEMPLATE));
        assertEquals("SUBSCRIPTION_CONFLICT", otherOpenid.getCode());

        assertEquals(1, credits(owner.getId()));
        assertEquals("openid-sub", jdbc.queryForObject(
            "SELECT subscribe_openid FROM user_reminder_channels WHERE user_id=?", String.class, owner.getId()));
    }

    /* ------------------------------ 发送结果分支 ------------------------------ */

    @Test
    void rejectedSendMarksFailedWithoutRefundingOrRetrying() {
        when(client.send(anyString(), anyString(), any())).thenReturn(43101);
        channel(owner.getId(), 1, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");

        dispatch.flushWeChat();

        Map<String, Object> failed = delivery(owner.getId(), "WECHAT");
        assertEquals("FAILED", failed.get("status"));
        assertEquals(1, ((Number) failed.get("attempts")).intValue());
        assertEquals("微信未受理（43101），请检查授权和模板后重新订阅", failed.get("note"));
        // 额度在发送前已扣，失败不退，避免无限重试骚扰用户
        assertEquals(0, credits(owner.getId()));
        verify(client, times(1)).send(anyString(), anyString(), any());

        dispatch.flushWeChat();
        assertEquals("FAILED", delivery(owner.getId(), "WECHAT").get("status"));
        verify(client, times(1)).send(anyString(), anyString(), any());
    }

    @Test
    void exceptionDuringSendMarksUnknownResultWithoutResend() {
        when(client.send(anyString(), anyString(), any())).thenThrow(new RuntimeException("socket timeout"));
        channel(owner.getId(), 1, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");

        dispatch.flushWeChat();

        Map<String, Object> failed = delivery(owner.getId(), "WECHAT");
        assertEquals("FAILED", failed.get("status"));
        assertEquals("微信请求未确认，请检查配置或重新订阅", failed.get("note"));
        assertEquals(1, ((Number) failed.get("attempts")).intValue());
        assertEquals(0, credits(owner.getId()));

        // 结果未知时不重发，避免用户被重复提醒
        dispatch.flushWeChat();
        verify(client, times(1)).send(anyString(), anyString(), any());
    }

    /* ------------------------------ 发送前复核 ------------------------------ */

    @Test
    void skipsWhenCreditsExhaustedBetweenEnqueueAndSend() {
        channel(owner.getId(), 1, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        jdbc.update("UPDATE user_reminder_channels SET subscribe_credits=0 WHERE user_id=?", owner.getId());

        dispatch.flushWeChat();

        Map<String, Object> skipped = delivery(owner.getId(), "WECHAT");
        assertEquals("SKIPPED", skipped.get("status"));
        assertEquals("订阅已用完、取消或账号已变更", skipped.get("note"));
        assertEquals(0, ((Number) skipped.get("attempts")).intValue());
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void skipsWhenSubscriptionWasCanceledAfterEnqueue() {
        channel(owner.getId(), 2, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        dispatch.cancel(owner);

        dispatch.flushWeChat();

        Map<String, Object> skipped = delivery(owner.getId(), "WECHAT");
        assertEquals("SKIPPED", skipped.get("status"));
        assertEquals("订阅已用完、取消或账号已变更", skipped.get("note"));
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void skipsWhenPlanPausedAfterEnqueue() {
        channel(owner.getId(), 2, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        jdbc.update("UPDATE medication_plans SET paused_at=CURRENT_TIMESTAMP WHERE id=?", planId);

        dispatch.flushWeChat();

        Map<String, Object> skipped = delivery(owner.getId(), "WECHAT");
        assertEquals("SKIPPED", skipped.get("status"));
        assertEquals("已过期或授权、任务已变更", skipped.get("note"));
        assertEquals(2, credits(owner.getId()));   // 未发送就不扣额度
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void skipsWhenTaskWasAlreadyTakenAfterEnqueue() {
        channel(owner.getId(), 2, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        jdbc.update("UPDATE reminder_tasks SET status='COMPLETED' WHERE id=?", taskId);

        dispatch.flushWeChat();

        Map<String, Object> skipped = delivery(owner.getId(), "WECHAT");
        assertEquals("SKIPPED", skipped.get("status"));
        assertEquals("已过期或授权、任务已变更", skipped.get("note"));
        assertEquals(2, credits(owner.getId()));
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void skipsWhenDeliveryWaitedLongerThanFifteenMinutes() {
        channel(owner.getId(), 2, "openid-owner");
        dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
        jdbc.update("""
            UPDATE reminder_deliveries SET created_at=?
             WHERE user_id=? AND channel='WECHAT'
            """, Timestamp.valueOf(LocalDateTime.now().minusMinutes(20)), owner.getId());

        dispatch.flushWeChat();

        Map<String, Object> skipped = delivery(owner.getId(), "WECHAT");
        assertEquals("SKIPPED", skipped.get("status"));
        assertEquals("已过期或授权、任务已变更", skipped.get("note"));
        assertEquals(2, credits(owner.getId()));
        verify(client, never()).send(anyString(), anyString(), any());
    }

    @Test
    void stuckSendingRowsAreSettledAsFailedBeforeNextBatch() {
        channel(owner.getId(), 5, "openid-owner");
        String stuckId = UUID.randomUUID().toString();
        LocalDateTime tenMinutesAgo = LocalDateTime.now().minusMinutes(10);
        jdbc.update("""
            INSERT INTO reminder_deliveries(id,user_id,profile_id,task_id,channel,status,attempts,subscription_id,note,created_at,updated_at)
            VALUES(?,?,?,?,'WECHAT','SENDING',1,?,'用药提醒已到时间',?,?)
            """, stuckId, owner.getId(), profileId, taskId,
            jdbc.queryForObject("SELECT subscription_id FROM user_reminder_channels WHERE user_id=?", String.class, owner.getId()),
            Timestamp.valueOf(tenMinutesAgo), Timestamp.valueOf(tenMinutesAgo));

        dispatch.flushWeChat();

        Map<String, Object> row = jdbc.queryForMap("SELECT status,note,attempts FROM reminder_deliveries WHERE id=?", stuckId);
        assertEquals("FAILED", row.get("status"));
        assertEquals("微信请求结果未知，请核对订阅", row.get("note"));
        // 卡住的上一条只收尾不重发，也不会影响同批次其他待发记录
        verify(client, never()).send(anyString(), anyString(), any());
        assertEquals(5, credits(owner.getId()));
    }

    @Test
    void eachFlushSendsAtMostThirtyPendingRows() {
        channel(owner.getId(), 40, "openid-owner");
        for (int i = 0; i < 35; i++) {
            String id = task(planId, LocalDateTime.now().plusMinutes(i + 1), "PENDING");
            dispatch.enqueue(owner.getId(), profileId, id, null, "DUE");
        }
        assertEquals(35, deliveries("WECHAT").size());

        dispatch.flushWeChat();
        assertEquals(30, jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='ACCEPTED'", Integer.class));
        assertEquals(5, jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='PENDING'", Integer.class));
        assertEquals(10, credits(owner.getId()));

        dispatch.flushWeChat();
        assertEquals(35, jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='ACCEPTED'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='PENDING'", Integer.class));
        assertEquals(5, credits(owner.getId()));
        verify(client, times(35)).send(anyString(), anyString(), any());
    }

    /* ------------------------------ 家属预警分支 ------------------------------ */

    private String alert(String userId, String type, String dedupeKey) {
        return alert(userId, type, dedupeKey, "尚未记录服用");
    }

    private String alert(String userId, String type, String dedupeKey, String title) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO reminder_alerts(id,user_id,alert_type,dedupe_key,title,body,channel)
            VALUES(?,?,?,?,?,?,'IN_APP')
            """, id, userId, type, dedupeKey, title, "请关注家人用药情况");
        return id;
    }

    private void family(User caregiver, boolean revoked, boolean careAlertsEnabled) {
        String relation = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_relations(id,profile_id,related_user_id,relation_type,status)
            VALUES(?,?,?,'CHILD','ACTIVE')
            """, relation, profileId, caregiver.getId());
        jdbc.update("""
            INSERT INTO care_authorizations(id,family_relation_id,permission_code,revoked_at)
            VALUES(?,?,'VIEW_REMINDERS',?)
            """, UUID.randomUUID().toString(), relation, revoked ? new Timestamp(System.currentTimeMillis()) : null);
        jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=? WHERE user_id=?",
            careAlertsEnabled, caregiver.getId());
    }

    @Test
    void caregiverAlertIsSentOnlyWhileAuthorizationAndPreferencesAllow() {
        String key = taskId + "|" + planId;

        // 1) 有效授权 + 开启照护预警：连续两次漏服预警送达并消耗照护者自己的额度
        User allowed = user("已授权家属");
        channel(allowed.getId(), 1, "openid-allowed");
        family(allowed, false, true);
        String alertAllowed = alert(allowed.getId(), "FAMILY_MISSED_STREAK_2", key, "连续两次漏服");
        dispatch.enqueue(allowed.getId(), profileId, null, alertAllowed, "FAMILY_MISSED_STREAK_2");
        dispatch.flushWeChat();
        assertEquals("ACCEPTED", delivery(allowed.getId(), "WECHAT").get("status"));
        assertEquals(0, credits(allowed.getId()));
        verify(client, times(1)).send(eq("openid-allowed"), eq("连续两次漏服预警"), any());

        // 2) 授权已撤销：发送前被复核拦下，不扣额度
        User revoked = user("撤销授权家属");
        channel(revoked.getId(), 1, "openid-revoked");
        family(revoked, true, true);
        String alertRevoked = alert(revoked.getId(), "FAMILY_MISSED_STREAK_2", key, "连续两次漏服");
        dispatch.enqueue(revoked.getId(), profileId, null, alertRevoked, "FAMILY_MISSED_STREAK_2");
        dispatch.flushWeChat();
        assertEquals("SKIPPED", delivery(revoked.getId(), "WECHAT").get("status"));
        assertEquals("已过期或授权、任务已变更", delivery(revoked.getId(), "WECHAT").get("note"));
        assertEquals(1, credits(revoked.getId()));
        verify(client, never()).send(eq("openid-revoked"), anyString(), any());

        // 3) 授权有效但家属关闭了接收照护预警：同样跳过
        User muted = user("关闭预警家属");
        channel(muted.getId(), 1, "openid-muted");
        family(muted, false, false);
        String alertMuted = alert(muted.getId(), "FAMILY_MISSED_STREAK_2", key, "连续两次漏服");
        dispatch.enqueue(muted.getId(), profileId, null, alertMuted, "FAMILY_MISSED_STREAK_2");
        dispatch.flushWeChat();
        assertEquals("SKIPPED", delivery(muted.getId(), "WECHAT").get("status"));
        assertEquals(1, credits(muted.getId()));
        verify(client, never()).send(eq("openid-muted"), anyString(), any());

        // 虚拟短信箱里三条预警各有一条模拟记录，消息文案带预警类型
        assertTrue(deliveries("SMS_DEMO").stream()
            .allMatch(r -> "SIMULATED".equals(r.get("status"))
                && String.valueOf(r.get("note")).startsWith("连续两次漏服预警，请在消息中心查看。")));
        assertEquals(3, deliveries("SMS_DEMO").size());
    }

    @Test
    void profileOwnerReceivesOwnDoseWarningAlert() {
        // 档案本人就是执行人：预警事件（task_id 为空）走"执行人本人"分支正常下发
        channel(owner.getId(), 1, "openid-owner");
        String alertId = alert(owner.getId(), "MISSED_DOSE_WARNING", taskId + "|" + planId);
        dispatch.enqueue(owner.getId(), profileId, null, alertId, "MISSED_DOSE_WARNING");
        assertEquals(1, deliveries("WECHAT").size());

        dispatch.flushWeChat();

        Map<String, Object> sent = delivery(owner.getId(), "WECHAT");
        assertEquals("ACCEPTED", sent.get("status"));
        assertEquals(0, credits(owner.getId()));
        verify(client, times(1)).send(eq("openid-owner"), eq("尚未记录服用"), any());
        assertEquals(alertId, sent.get("alert_id"));
        assertFalse(String.valueOf(sent.get("note")).contains("用药提醒已到时间"));
    }
}