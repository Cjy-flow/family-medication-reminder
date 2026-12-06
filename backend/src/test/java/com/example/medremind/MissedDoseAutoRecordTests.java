package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.SystemActor;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.ReminderAlertService;
import com.example.medremind.service.ReminderPreferenceService;
import com.example.medremind.service.SmsGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 漏服两阶段扫描集成测试：直接调用带参入口注入固定时间，不依赖 Quartz 调度。
 *
 * 造数全部走 JdbcTemplate 以贴合生产 SQL 的列口径；H2 与真实库的差异由
 * isolation-schema.sql 补齐（users/user_roles 仍由 JPA 建）。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:missedauto;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class MissedDoseAutoRecordTests {

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 9, 19, 10, 0);

    @Autowired JdbcTemplate jdbc;
    @Autowired ReminderAlertService alerts;
    @Autowired ReminderPreferenceService prefs;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;

    @MockitoBean SmsGateway sms;

    User a;
    String profileId;
    String planId;
    String medicineName;

    @BeforeEach
    void prepare() {
        // H2 内存库跨测试方法共享，清空业务表但保留 users / user_roles。
        for (String table : List.of("reminder_alerts", "medication_records", "reminder_tasks",
            "user_notifications", "user_reminder_channels", "care_authorizations",
            "family_relations", "medication_plans", "medication_profiles",
            "medicine_categories", "medicines")) {
            jdbc.update("DELETE FROM " + table);
        }
        if (!roles.existsById("USER")) roles.save(new Role("USER", "USER"));
        a = user();
        channel(a.getId(), 30, 60);
        profileId = profile(a.getId(), a.getId(), a.getId(), "虚构用药档案");

        String category = UUID.randomUUID().toString();
        String medicine = UUID.randomUUID().toString();
        medicineName = "测试药品" + medicine.substring(0, 6);
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?,?,1,'PUBLISHED',?)",
            medicine, medicineName, medicineName, category, a.getId());

        planId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled)
            VALUES(?,?,?,?,'ACTIVE',NULL,1)
            """, planId, profileId, medicine, a.getId());
    }

    private User user() {
        String id = UUID.randomUUID().toString();
        User u = new User(id, "missed_" + id.substring(0, 8), encoder.encode("TestPassword123"), "漏服测试用户");
        u.addRole(roles.findById("USER").orElseThrow());
        return users.saveAndFlush(u);
    }

    private void channel(String userId, int warning, int auto) {
        jdbc.update("INSERT INTO user_reminder_channels(user_id,missed_warning_minutes,auto_missed_minutes) VALUES(?,?,?)",
            userId, warning, auto);
    }

    private String profile(String owner, String primary, String creator, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,owner_user_id,primary_contact_user_id,created_by,profile_type,display_name,status)
            VALUES(?,?,?,?,'SELF',?,'ACTIVE')
            """, id, owner, primary, creator, name);
        return id;
    }

    private String task(LocalDateTime scheduled, String status, String sourceTaskId) {
        String id = UUID.randomUUID().toString();
        if (sourceTaskId == null) {
            jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,?)",
                id, planId, Timestamp.valueOf(scheduled), status);
        } else {
            jdbc.update("INSERT INTO reminder_tasks(id,plan_id,source_task_id,scheduled_at,status) VALUES(?,?,?,?,?)",
                id, planId, sourceTaskId, Timestamp.valueOf(scheduled), status);
        }
        return id;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private String status(String taskId) {
        return jdbc.queryForObject("SELECT status FROM reminder_tasks WHERE id=?", String.class, taskId);
    }

    private int alerts(String type, String dedupeKey) {
        return count("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type=? AND dedupe_key=?", type, dedupeKey);
    }

    /** 39 分钟：只预警、不改状态、不落服药记录。 */
    @Test
    void warningOnlyBeforeAutoThreshold() {
        String task = task(BASE.minusMinutes(39), "PENDING", null);

        alerts.scanMissedDoses(BASE);

        assertEquals("PENDING", status(task));
        assertEquals(1, alerts("MISSED_DOSE_WARNING", task));
        assertEquals(0, alerts("MISSED_DOSE_RECORDED", task));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE title LIKE '%漏服预警%'"));
    }

    /** 90 分钟：条件 UPDATE + 系统 actor 服药记录 + RECORDED 告警。 */
    @Test
    void autoRecordAfterThreshold() {
        String task = task(BASE.minusMinutes(90), "PENDING", null);

        alerts.scanMissedDoses(BASE);

        assertEquals("MISSED", status(task));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        Map<String, Object> record = jdbc.queryForMap("SELECT * FROM medication_records WHERE reminder_task_id=?", task);
        assertEquals(SystemActor.USER_ID, record.get("actor_id"));
        assertEquals("SYSTEM", record.get("actor_role"));
        assertEquals("MISSED", record.get("action"));
        assertEquals(medicineName, record.get("medicine_name"));
        assertEquals(1, alerts("MISSED_DOSE_RECORDED", task));
        assertEquals(0, alerts("MISSED_DOSE_WARNING", task));
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE title LIKE '%已记录漏服%'"));
    }

    /** 先 39 分钟预警、再 90 分钟落库：两种告警互不吞掉。 */
    @Test
    void twoPhasesKeepBothAlertTypes() {
        String task = task(BASE.minusMinutes(39), "PENDING", null);

        alerts.scanMissedDoses(BASE);
        assertEquals("PENDING", status(task));
        assertEquals(1, alerts("MISSED_DOSE_WARNING", task));
        assertEquals(0, alerts("MISSED_DOSE_RECORDED", task));

        alerts.scanMissedDoses(BASE.plusMinutes(51));
        assertEquals("MISSED", status(task));
        assertEquals(1, alerts("MISSED_DOSE_WARNING", task));
        assertEquals(1, alerts("MISSED_DOSE_RECORDED", task));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
    }

    /** 延后谱系：判定取 root 的原定时间，而非 carrier 的延后时间。 */
    @Test
    void postponedCarrierUsesRootTime() {
        String root = task(BASE.minusMinutes(100), "POSTPONED", null);
        String carrier = task(BASE.minusMinutes(10), "PENDING", root);

        alerts.scanMissedDoses(BASE);

        assertEquals("POSTPONED", status(root));
        assertEquals("MISSED", status(carrier));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", carrier));
        assertEquals(1, alerts("MISSED_DOSE_RECORDED", carrier));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", root));
    }

    /** 同一时刻重复扫描：一条记录、一条 RECORDED 告警。 */
    @Test
    void idempotentAcrossRepeatedScans() {
        String task = task(BASE.minusMinutes(90), "PENDING", null);

        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE);

        assertEquals("MISSED", status(task));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        assertEquals(1, alerts("MISSED_DOSE_RECORDED", task));
    }

    /** 总开关关闭：超过阈值仍只预警，不落库。 */
    @Test
    void autoDisabledKeepsPendingButWarns() {
        String task = task(BASE.minusMinutes(90), "PENDING", null);
        ReflectionTestUtils.setField(alerts, "autoEnabled", false);
        try {
            alerts.scanMissedDoses(BASE);

            assertEquals("PENDING", status(task));
            assertEquals(1, alerts("MISSED_DOSE_WARNING", task));
            assertEquals(0, alerts("MISSED_DOSE_RECORDED", task));
            assertEquals(0, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        } finally {
            ReflectionTestUtils.setField(alerts, "autoEnabled", true);
        }
    }

    /** 自动阈值取档案负责人（owner）的值，不取家属的值。 */
    @Test
    void autoThresholdUsesProfileOwner() {
        User family = user();
        channel(family.getId(), 10, 15);
        jdbc.update("UPDATE user_reminder_channels SET auto_missed_minutes=120 WHERE user_id=?", a.getId());
        jdbc.update("UPDATE medication_profiles SET owner_user_id=?, primary_contact_user_id=?, created_by=? WHERE id=?",
            a.getId(), family.getId(), family.getId(), profileId);
        String task = task(BASE.minusMinutes(90), "PENDING", null);

        alerts.scanMissedDoses(BASE);

        assertEquals(120, prefs.autoMinutesForProfile(profileId));
        assertEquals("PENDING", status(task));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        assertEquals(0, alerts("MISSED_DOSE_RECORDED", task));
        // owner 的预警值 30、家属 10 均已越过阈值，两人各收一条预警
        assertEquals(2, count("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='MISSED_DOSE_WARNING' AND dedupe_key=?", task));
    }

    /** 未来剂次不在扫描窗口内。 */
    @Test
    void futureCarrierUntouched() {
        String task = task(BASE.plusMinutes(10), "PENDING", null);

        alerts.scanMissedDoses(BASE);

        assertEquals("PENDING", status(task));
        assertEquals(0, count("SELECT COUNT(*) FROM reminder_alerts"));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records"));
    }

    /** 已删除计划不参与扫描。 */
    @Test
    void deletedPlanSkipped() {
        jdbc.update("UPDATE medication_plans SET deleted_at=? WHERE id=?", Timestamp.valueOf(BASE), planId);
        String task = task(BASE.minusMinutes(90), "PENDING", null);

        alerts.scanMissedDoses(BASE);

        assertEquals("PENDING", status(task));
        assertEquals(0, count("SELECT COUNT(*) FROM reminder_alerts"));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records"));
    }

    /** 已 MISSED 的任务即使时间窗口再次覆盖也不重复处理。 */
    @Test
    void alreadyMissedNotRescanned() {
        String task = task(BASE.minusMinutes(90), "PENDING", null);

        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE.plusHours(2));

        assertEquals("MISSED", status(task));
        assertEquals(1, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", task));
        assertEquals(1, alerts("MISSED_DOSE_RECORDED", task));
        assertEquals(0, alerts("MISSED_DOSE_WARNING", task));
    }
}
