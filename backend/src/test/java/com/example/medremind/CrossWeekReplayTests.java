package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.ReminderDeliveryScheduler;
import com.example.medremind.service.ReminderDispatch;
import com.example.medremind.service.ReminderService;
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

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 跨周回放：在内存库里完整跑一周的"5 个用药计划 × 每日 3 次 × 7 天 = 105 剂"，
 * 逐日推进"到点登记 → 微信刷新 → 用户打卡"，核对任务、三渠道投递台账与服药记录逐条对应。
 *
 * 时间由测试自己推进（任务按固定周一起点造数，确认走补记路径，不依赖系统时钟跨周）；
 * 调度与投递仍走真实业务方法（ReminderDispatch / ReminderService.act / ReminderDeliveryScheduler），
 * 只有微信外发与短信网关换成测试替身。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:crossweek;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false",
    "app.reminder.delivery-enabled=true"
})
@Sql("/isolation-schema.sql")
class CrossWeekReplayTests {

    private static final String TEMPLATE = "tpl-dose";
    private static final int PLANS = 5;
    private static final int DAYS = 7;
    private static final LocalTime[] SLOTS = {LocalTime.of(8, 0), LocalTime.of(12, 30), LocalTime.of(20, 0)};
    /** 回放的一周从 6 天前开始，到"今天"结束，所有剂次都在当前时间之前，可走补记打卡。 */
    private static final LocalDate WEEK_START = LocalDate.now().minusDays(DAYS - 1);

    @Autowired JdbcTemplate jdbc;
    @Autowired ReminderDispatch dispatch;
    @Autowired ReminderService reminderService;
    @Autowired ReminderDeliveryScheduler scheduler;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @MockitoBean WeChatReminderClient client;
    @MockitoBean WeChatService wechat;
    @MockitoBean SmsGateway sms;

    User owner;
    String profileId;
    final List<String> planIds = new ArrayList<>();

    @BeforeEach
    void prepare() {
        when(client.templateId()).thenReturn(TEMPLATE);
        when(client.send(anyString(), anyString(), any())).thenReturn(0);
        when(wechat.realConfigured()).thenReturn(true);
        for (String table : List.of("plan_stock_allocations", "plan_stock_drafts", "plan_stock_boxes",
            "plan_stock_issues", "missed_dose_streaks", "low_stock_latches", "profile_medicines",
            "reminder_deliveries", "reminder_alerts", "medication_records", "reminder_tasks",
            "user_notifications", "user_reminder_channels", "care_authorizations", "family_relations",
            "medication_plans", "medication_profiles", "medicine_categories", "medicines")) {
            jdbc.update("DELETE FROM " + table);
        }
        if (!roles.existsById("USER")) roles.save(new Role("USER", "USER"));
        owner = owner();
        profileId = profile(owner.getId());

        String category = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        // 每个计划一个药，每次 1 片、共 100 片，一周 18 次确认足够扣且不会触发低库存
        planIds.clear();
        for (int i = 0; i < PLANS; i++) {
            String medicineId = UUID.randomUUID().toString();
            jdbc.update("""
                INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by)
                VALUES(?,?,?,?,1,'PUBLISHED',?)
                """, medicineId, "回放测试药" + (i + 1), "回放测试药" + (i + 1), category, owner.getId());
            planIds.add(plan(planId(i), medicineId));
        }
        // 订阅额度 120：一周 105 条之后应剩 15
        jdbc.update("""
            INSERT INTO user_reminder_channels(user_id,subscribe_credits,subscription_id,subscribe_openid,subscribe_template,
                                                dose_warning_enabled,care_alerts_enabled)
            VALUES(?,?,?,?,?,TRUE,TRUE)
            """, owner.getId(), 120, UUID.randomUUID().toString(), "openid-replay", TEMPLATE);
    }

    private String planId(int i) { return "replay-plan-" + i; }

    private User owner() {
        String id = UUID.randomUUID().toString();
        User u = new User(id, "replay_" + id.substring(0, 8), encoder.encode("TestPassword123"), "回放测试用户");
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private String profile(String ownerId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,display_name,status)
            VALUES(?,?,?,?,'SELF',?,'ACTIVE')
            """, id, ownerId, ownerId, ownerId, "回放用药档案");
        return id;
    }

    private String plan(String id, String medicineId) {
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,paused_at,care_pending,
                                         source_type,dosage_text,frequency_text,start_date,end_date,
                                         remaining_quantity,dose_amount,dose_unit,quantity_unit)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,NULL,0,'SELF_OTC','每次 1 片','每日三次',?,?,?,?,'片','片')
            """, id, profileId, medicineId, owner.getId(),
            Date.valueOf(WEEK_START), Date.valueOf(WEEK_START.plusDays(DAYS + 20)), 100, 1);
        return id;
    }

    private String task(String planId, LocalDateTime scheduledAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,'PENDING')",
            id, planId, Timestamp.valueOf(scheduledAt));
        return id;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private int credits() {
        return count("SELECT subscribe_credits FROM user_reminder_channels WHERE user_id=?", owner.getId());
    }

    private int pendingWeChat() {
        return count("SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='PENDING'");
    }

    @Test
    void replaysSevenDaysAcrossFivePlansWithZeroMissingOrDuplicateDeliveries() {
        int enqueued = 0;
        int flushRounds = 0;
        int confirmed = 0;

        for (int day = 0; day < DAYS; day++) {
            LocalDate date = WEEK_START.plusDays(day);
            List<String[]> doses = new ArrayList<>();   // [planId, slot, taskId]

            // 1) 当日到点：每剂写入站内提醒 + 虚拟短信 + 微信待发（与 ReminderDeliveryScheduler 同一组 SQL）
            for (String planId : planIds) {
                for (int slot = 0; slot < SLOTS.length; slot++) {
                    String taskId = task(planId, date.atTime(SLOTS[slot]));
                    jdbc.update("""
                        INSERT IGNORE INTO reminder_deliveries(id,user_id,task_id,channel,status,attempts,note)
                        VALUES(?,?,?,'IN_APP','CREATED',1,'已写入站内消息')
                        """, UUID.randomUUID().toString(), owner.getId(), taskId);
                    dispatch.enqueue(owner.getId(), profileId, taskId, null, "DUE");
                    doses.add(new String[]{planId, String.valueOf(slot), taskId});
                    enqueued++;
                }
            }
            assertEquals(15, doses.size());

            // 2) 投递刷新：一轮最多 30 条，一天 15 条正好一轮发完
            dispatch.flushWeChat();
            flushRounds++;
            assertEquals(0, pendingWeChat(), "第 " + (day + 1) + " 天不应残留待发微信");
            assertEquals(15L * (day + 1), count("""
                SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='ACCEPTED'
                """), "第 " + (day + 1) + " 天累计受理的微信提醒数不对");

            // 3) 打卡：前 4 天全部确认；最后 3 天只漏掉每天 20:00 那一剂（5 计划 × 3 天 = 15 剂未打卡）
            // 提醒受理从不等于已服药：第 1 天提醒全部受理、尚未打卡时，服药记录仍是 0
            if (day == 0) {
                assertEquals(0, count("SELECT COUNT(*) FROM medication_records"));
                assertEquals(0, count("SELECT COUNT(*) FROM reminder_tasks WHERE status='COMPLETED'"));
            }
            for (String[] dose : doses) {
                int slot = Integer.parseInt(dose[1]);
                boolean leftUnconfirmed = slot == SLOTS.length - 1 && day >= DAYS - 3;
                if (leftUnconfirmed) continue;
                reminderService.act(owner, dose[2],
                    new ReminderDtos.ActionRequest("TAKEN", null, null, null, null, null));
                confirmed++;
            }
            assertEquals(15L * (day + 1) * 3, count("SELECT COUNT(*) FROM reminder_deliveries"),
                "每剂应恰好 3 条渠道记录（站内 / 虚拟短信 / 微信）");
        }

        // ---------- 规模与幂等总结 ----------
        assertEquals(PLANS * SLOTS.length * DAYS, enqueued);
        assertEquals(105, enqueued);
        assertEquals(DAYS, flushRounds);
        assertEquals(90, confirmed);

        // 任务：105 剂 = 90 已确认 + 15 待确认，没有任何漏服误标或重复生成
        assertEquals(105, count("SELECT COUNT(*) FROM reminder_tasks"));
        assertEquals(90, count("SELECT COUNT(*) FROM reminder_tasks WHERE status='COMPLETED'"));
        assertEquals(15, count("SELECT COUNT(*) FROM reminder_tasks WHERE status='PENDING'"));
        assertEquals(0, count("SELECT COUNT(*) FROM reminder_tasks WHERE status NOT IN ('COMPLETED','PENDING')"));
        assertEquals(105, count("SELECT COUNT(*) FROM (SELECT DISTINCT plan_id, scheduled_at FROM reminder_tasks) x"));

        // 投递台账：315 条 = 105 剂 × 3 渠道；漏发 0、重复 0、失败/跳过 0
        assertEquals(105, count("SELECT COUNT(*) FROM reminder_deliveries WHERE channel='IN_APP' AND status='CREATED'"));
        assertEquals(105, count("SELECT COUNT(*) FROM reminder_deliveries WHERE channel='SMS_DEMO' AND status='SIMULATED'"));
        assertEquals(105, count("SELECT COUNT(*) FROM reminder_deliveries WHERE channel='WECHAT' AND status='ACCEPTED'"));
        assertEquals(315, count("SELECT COUNT(*) FROM reminder_deliveries"));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM reminder_deliveries WHERE status IN ('FAILED','SKIPPED','PENDING','SENDING')
            """));
        assertEquals(105, count("SELECT COUNT(DISTINCT task_id) FROM reminder_deliveries"));
        // 漏发：没有任何一剂缺少某个渠道
        assertEquals(0, count("""
            SELECT COUNT(*) FROM reminder_tasks t WHERE
              (SELECT COUNT(*) FROM reminder_deliveries d WHERE d.task_id=t.id) <> 3
            """));
        // 重复：同一剂同一渠道不超过 1 条
        assertEquals(0, count("""
            SELECT COUNT(*) FROM (
              SELECT task_id,channel FROM reminder_deliveries GROUP BY task_id,channel HAVING COUNT(*)>1
            ) dup
            """));

        // 微信额度：120 - 105 = 15，每剂恰好扣 1 次、外发 105 次
        assertEquals(15, credits());
        verify(client, times(105)).send(anyString(), anyString(), any());

        // 服药记录：90 条 TAKEN 与 90 个 COMPLETED 任务一一对应，未打卡的 15 剂没有记录
        assertEquals(90, count("SELECT COUNT(*) FROM medication_records WHERE action='TAKEN' AND voided_at IS NULL"));
        assertEquals(90, count("SELECT COUNT(DISTINCT reminder_task_id) FROM medication_records"));
        assertEquals(90, count("""
            SELECT COUNT(*) FROM reminder_tasks t
             WHERE t.status='COMPLETED'
               AND (SELECT COUNT(*) FROM medication_records r WHERE r.reminder_task_id=t.id AND r.action='TAKEN')=1
            """));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM reminder_tasks t
             WHERE t.status='PENDING' AND EXISTS (SELECT 1 FROM medication_records r WHERE r.reminder_task_id=t.id)
            """));

        // 关键结论：15 剂"提醒已受理但无人打卡"——提醒投递成功不代表服药完成，台账保留在待确认
        assertEquals(15, count("""
            SELECT COUNT(*) FROM reminder_tasks t
             WHERE t.status='PENDING'
               AND EXISTS (SELECT 1 FROM reminder_deliveries d WHERE d.task_id=t.id AND d.channel='WECHAT' AND d.status='ACCEPTED')
            """));
        // 实际库存随打卡扣减：每个计划 100 - 18 = 82 片
        for (String planId : planIds) {
            assertEquals(0, new java.math.BigDecimal("82").compareTo(jdbc.queryForObject(
                "SELECT remaining_quantity FROM medication_plans WHERE id=?", java.math.BigDecimal.class, planId)));
        }
    }

    @Test
    void dueTickDeliversOnlyFreshPendingTasksAndIsIdempotent() {
        LocalDateTime now = LocalDateTime.now();
        String dueA = task(planId(0), now.minusMinutes(2));
        String dueB = task(planId(0), now.minusMinutes(1));
        String stale = task(planId(0), now.minusMinutes(30));      // 超出 15 分钟投递窗口
        String future = task(planId(0), now.plusMinutes(10));      // 尚未到点
        String pausedPlan = UUID.randomUUID().toString();
        String pausedMedicine = UUID.randomUUID().toString();
        String pausedCategory = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", pausedCategory);
        jdbc.update("""
            INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by)
            VALUES(?,?,?,?,1,'PUBLISHED',?)
            """, pausedMedicine, "暂停计划测试药", "暂停计划测试药", pausedCategory, owner.getId());
        plan(pausedPlan, pausedMedicine);
        jdbc.update("UPDATE medication_plans SET paused_at=CURRENT_TIMESTAMP WHERE id=?", pausedPlan);
        String inPausedPlan = task(pausedPlan, now.minusMinutes(2));

        scheduler.deliverDue();

        // 只有窗口内的两条待办被投递：每剂 站内 1 + 虚拟短信 1 + 微信受理 1
        for (String delivered : List.of(dueA, dueB)) {
            assertEquals(1, count("SELECT COUNT(*) FROM reminder_deliveries WHERE task_id=? AND channel='IN_APP' AND status='CREATED'", delivered));
            assertEquals(1, count("SELECT COUNT(*) FROM reminder_deliveries WHERE task_id=? AND channel='SMS_DEMO' AND status='SIMULATED'", delivered));
            assertEquals(1, count("SELECT COUNT(*) FROM reminder_deliveries WHERE task_id=? AND channel='WECHAT' AND status='ACCEPTED'", delivered));
        }
        assertEquals(118, credits());
        verify(client, times(2)).send(anyString(), anyString(), any());
        assertEquals(2, count("SELECT COUNT(*) FROM user_notifications WHERE category='SYSTEM'"));

        // 暂停计划、过期窗口、未来剂次都不投递
        for (String untouched : List.of(inPausedPlan, stale, future)) {
            assertEquals(0, count("SELECT COUNT(*) FROM reminder_deliveries WHERE task_id=?", untouched));
            assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM reminder_tasks WHERE id=?", String.class, untouched));
        }
        // 也不因缺交付而误扣额度
        assertEquals(118, credits());

        // 再跑一轮调度：已投递的剂次不会重复发通知、重复扣额度
        scheduler.deliverDue();
        assertEquals(6, count("SELECT COUNT(*) FROM reminder_deliveries"));
        assertEquals(2, count("SELECT COUNT(*) FROM user_notifications WHERE category='SYSTEM'"));
        assertEquals(118, credits());
        verify(client, times(2)).send(anyString(), anyString(), any());
    }
}