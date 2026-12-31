package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.SystemActor;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.ReminderAlertService;
import com.example.medremind.service.ReminderService;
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
    @Autowired ReminderService reminderService;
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
        // V35 由另一代理在迁移与 isolation-schema.sql 中同步；这里建一次幂等表，
        // 避免本测试类先于对方改动执行时整类失败。
        jdbc.update("""
            CREATE TABLE IF NOT EXISTS missed_dose_streaks (
              profile_id VARCHAR(36) NOT NULL, plan_id VARCHAR(36) NOT NULL,
              streak_count INT NOT NULL DEFAULT 0, last_missed_at TIMESTAMP NULL,
              family_notified_2x_at TIMESTAMP NULL,
              PRIMARY KEY (profile_id, plan_id))
            """);
        // H2 内存库跨测试方法共享，清空业务表但保留 users / user_roles。
        for (String table : List.of("reminder_alerts", "medication_records", "reminder_tasks",
            "user_notifications", "user_reminder_channels", "care_authorizations",
            "family_relations", "medication_plans", "medication_profiles",
            "medicine_categories", "medicines", "missed_dose_streaks")) {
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

    /** 在册家属 + 一条有效授权；revoked=true 时模拟授权已撤销 */
    private void family(String userId, boolean revoked) {
        String relation = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO family_relations(id,profile_id,related_user_id,relation_type,status)
            VALUES(?,?,?,'CHILD','ACTIVE')
            """, relation, profileId, userId);
        jdbc.update("""
            INSERT INTO care_authorizations(id,family_relation_id,permission_code,revoked_at)
            VALUES(?,?,'VIEW_REMINDERS',?)
            """, UUID.randomUUID().toString(), relation, revoked ? Timestamp.valueOf(BASE) : null);
    }

    private int streakCount() {
        Integer n = jdbc.queryForObject(
            "SELECT streak_count FROM missed_dose_streaks WHERE profile_id=? AND plan_id=?",
            Integer.class, profileId, planId);
        return n == null ? 0 : n;
    }

    private int streak2Alerts(String userId) {
        return count("""
            SELECT COUNT(*) FROM reminder_alerts
             WHERE alert_type='FAMILY_MISSED_STREAK_2' AND user_id=? AND dedupe_key LIKE '%STREAK2'
            """, userId);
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

    private int userAlerts(User user) {
        return count("SELECT COUNT(*) FROM reminder_alerts WHERE user_id=? AND alert_type='MISSED_DOSE_WARNING'", user.getId());
    }

    @Test
    void warnsOnceAtGracePeriodWithoutWritingMedicationRecord() {
        jdbc.update("UPDATE user_reminder_channels SET missed_warning_minutes=30 WHERE user_id=?", a.getId());
        String id = task(BASE.minusMinutes(29), "PENDING", null);
        alerts.scanMissedDoses(BASE);
        assertEquals(0, userAlerts(a));
        alerts.scanMissedDoses(BASE.plusMinutes(1));
        alerts.scanMissedDoses(BASE.plusMinutes(30));
        assertEquals(1, userAlerts(a));
        assertEquals("PENDING", status(id));
        assertEquals(0, count("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=?", id));
    }

    @Test
    void recordedSkippedCancelledAndDisabledWarningsRemainSilent() {
        jdbc.update("UPDATE user_reminder_channels SET missed_warning_minutes=30 WHERE user_id=?", a.getId());
        for (String status : List.of("COMPLETED", "SKIPPED", "CANCELLED", "MISSED")) {
            task(BASE.minusMinutes(45), status, null);
        }
        alerts.scanMissedDoses(BASE);
        assertEquals(0, userAlerts(a));
        jdbc.update("UPDATE user_reminder_channels SET dose_warning_enabled=FALSE WHERE user_id=?", a.getId());
        task(BASE.minusMinutes(45), "PENDING", null);
        alerts.scanMissedDoses(BASE);
        assertEquals(0, userAlerts(a));
    }

    @Test
    void recordedDuringGracePeriodDoesNotWarn() {
        String id = task(BASE.minusMinutes(20), "PENDING", null);
        alerts.scanMissedDoses(BASE);
        assertEquals(0, userAlerts(a));
        jdbc.update("UPDATE reminder_tasks SET status='COMPLETED' WHERE id=?", id);
        alerts.scanMissedDoses(BASE.plusMinutes(20));
        assertEquals(0, userAlerts(a));
    }

    @Test
    void familyRequiresBothActivePermissionAndOptIn() {
        User optedIn = user();
        User passive = user();
        User revoked = user();
        User stranger = user();
        jdbc.update("UPDATE user_reminder_channels SET missed_warning_minutes=30 WHERE user_id=?", a.getId());
        for (User caregiver : List.of(optedIn, passive, revoked, stranger)) channel(caregiver.getId(), 30, 60);
        family(optedIn.getId(), false);
        family(passive.getId(), false);
        family(revoked.getId(), true);
        for (User caregiver : List.of(optedIn, revoked, stranger)) {
            jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=TRUE WHERE user_id=?", caregiver.getId());
        }
        task(BASE.minusMinutes(45), "PENDING", null);
        // 单次漏服只通知执行人，不向任何家属发送尚未记录服用预警。
        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE.plusMinutes(30));
        assertEquals(1, userAlerts(a));
        assertEquals(0, userAlerts(optedIn));
        assertEquals(0, userAlerts(passive));
        assertEquals(0, userAlerts(revoked));
        assertEquals(0, userAlerts(stranger));
        assertEquals(1, streakCount());
        assertEquals(0, streak2Alerts(optedIn.getId()));
    }

    @Test
    void familyOnlyAlertedAfterTwoConsecutiveMissedDosesAndOptInRequired() {
        prefs.updateRules(a, 30, 60, true, false, false, 10, 1);
        User optedIn = user();
        User passive = user();
        User revoked = user();
        User stranger = user();
        for (User caregiver : List.of(optedIn, passive, revoked, stranger)) channel(caregiver.getId(), 30, 60);
        family(optedIn.getId(), false);
        family(passive.getId(), false);
        family(revoked.getId(), true);
        for (User caregiver : List.of(optedIn, revoked, stranger)) {
            jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=TRUE WHERE user_id=?", caregiver.getId());
        }
        task(BASE.minusMinutes(45), "PENDING", null);
        task(BASE.plusMinutes(45), "PENDING", null);

        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE.plusMinutes(30));
        assertEquals(1, streakCount());
        assertEquals(0, streak2Alerts(optedIn.getId()));

        alerts.scanMissedDoses(BASE.plusMinutes(75));
        alerts.scanMissedDoses(BASE.plusMinutes(105));
        assertEquals(2, streakCount());
        assertEquals(1, streak2Alerts(optedIn.getId()));
        assertEquals(0, streak2Alerts(passive.getId()));
        assertEquals(0, streak2Alerts(revoked.getId()));
        assertEquals(0, streak2Alerts(stranger.getId()));
        assertEquals(0, userAlerts(optedIn));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM user_notifications
             WHERE user_id=? AND title LIKE '连续两次漏服%' AND read_at IS NULL
            """, optedIn.getId()));
        // 同一轮连续漏服不重复发送家属预警。
        alerts.scanMissedDoses(BASE.plusMinutes(120));
        assertEquals(1, streak2Alerts(optedIn.getId()));
    }

    @Test
    void takenOrSkippedResetsStreakAndNextTwoMissesAlertAgain() {
        prefs.updateRules(a, 30, 60, true, false, false, 10, 1);
        User caregiver = user();
        channel(caregiver.getId(), 30, 60);
        family(caregiver.getId(), false);
        jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=TRUE WHERE user_id=?", caregiver.getId());

        task(BASE.minusMinutes(45), "PENDING", null);
        String interrupted = task(BASE.minusMinutes(15), "PENDING", null);
        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE.plusMinutes(30));
        assertEquals(1, streakCount());
        reminderService.act(a, interrupted, new ReminderDtos.ActionRequest("TAKEN", null, null, null, null, null));
        assertEquals(0, streakCount());

        task(BASE.plusMinutes(90), "PENDING", null);
        task(BASE.plusMinutes(150), "PENDING", null);
        task(BASE.plusMinutes(270), "PENDING", null);
        alerts.scanMissedDoses(BASE.plusMinutes(120));
        alerts.scanMissedDoses(BASE.plusMinutes(150));
        alerts.scanMissedDoses(BASE.plusMinutes(180));
        alerts.scanMissedDoses(BASE.plusMinutes(210));
        assertEquals(2, streakCount());
        assertEquals(1, streak2Alerts(caregiver.getId()));
        // 第三次连续漏服不再重复发送，需等下一次计数复位后的连续两次。
        alerts.scanMissedDoses(BASE.plusMinutes(300));
        alerts.scanMissedDoses(BASE.plusMinutes(330));
        assertEquals(3, streakCount());
        assertEquals(1, streak2Alerts(caregiver.getId()));
        reminderService.act(a, task(BASE.plusMinutes(400), "PENDING", null),
            new ReminderDtos.ActionRequest("SKIPPED", null, null, null, null, null));
        assertEquals(0, streakCount());
    }

    @Test
    void correctingEarlierDoseRetainsLaterMissAndAllowsNewStreak() {
        String first = task(BASE.minusMinutes(20), "PENDING", null);
        String second = task(BASE.minusMinutes(10), "PENDING", null);
        var miss = new ReminderDtos.ActionRequest("MISSED", null, null, null);
        reminderService.act(a, first, miss);
        reminderService.act(a, second, miss);
        assertEquals(2, streakCount());
        reminderService.act(a, first, new ReminderDtos.ActionRequest("TAKEN", null, null, null));
        assertEquals(1, streakCount());
        reminderService.act(a, task(BASE, "PENDING", null), miss);
        assertEquals(2, streakCount());
    }

    @Test
    void manualMissedActionAlsoCountsTowardFamilyStreak() {
        prefs.updateRules(a, 30, 60, true, false, false, 10, 1);
        User caregiver = user();
        channel(caregiver.getId(), 30, 60);
        family(caregiver.getId(), false);
        jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=TRUE WHERE user_id=?", caregiver.getId());

        String first = task(BASE.minusMinutes(10), "PENDING", null);
        String second = task(BASE, "PENDING", null);
        reminderService.act(a, first, new ReminderDtos.ActionRequest("MISSED", null, null, null));
        assertEquals(1, streakCount());
        assertEquals(0, streak2Alerts(caregiver.getId()));
        reminderService.act(a, second, new ReminderDtos.ActionRequest("MISSED", null, null, null));
        assertEquals(2, streakCount());
        assertEquals(1, streak2Alerts(caregiver.getId()));
    }

    @Test
    void snoozeStartsAtOriginalTimeWarningWinsAndMakeupVoidsSystemMark() {
        var error = com.example.medremind.exception.BusinessException.class;
        org.junit.jupiter.api.Assertions.assertThrows(error,()->prefs.updateRules(a,90,90,true,false,true,30,3));
        org.junit.jupiter.api.Assertions.assertThrows(error,()->prefs.updateRules(a,90,120,true,false,true,31,3));
        prefs.updateRules(a,90,120,true,false,true,30,2);
        org.junit.jupiter.api.Assertions.assertThrows(error,()->prefs.updateRules(a,90,120,true,false,true,10,3));
        org.junit.jupiter.api.Assertions.assertThrows(error,()->prefs.updateRules(a,90,91,true,false,true,10,2));
        var due=BASE.minusHours(2);
        String id=task(due,"PENDING",null);
        for (int n:List.of(29,30,30,60,90,90,119)) alerts.scanMissedDoses(due.plusMinutes(n));
        assertEquals(2,count("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='SNOOZE'"));
        assertEquals(1,userAlerts(a));
        assertEquals("PENDING",status(id));
        alerts.scanMissedDoses(BASE);
        alerts.scanMissedDoses(BASE.plusMinutes(3));
        assertEquals("MISSED",status(id));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_records WHERE actor_role='SYSTEM' AND action='MISSED'"));
        reminderService.act(a,id,new com.example.medremind.dto.ReminderDtos.ActionRequest("TAKEN",null,null,null,null,null));
        assertEquals("COMPLETED",status(id));
        assertEquals(0,count("SELECT COUNT(*) FROM medication_records WHERE action='MISSED' AND voided_at IS NULL"));
        alerts.scanMissedDoses(BASE.plusHours(1));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_records WHERE voided_at IS NULL"));
    }

    @Test
    void postponedDoseStillUsesOriginalClockAndTerminalTimesAreSilent() {
        prefs.updateRules(a,90,120,true,false,true,30,2);
        String root=task(BASE.minusHours(2),"POSTPONED",null);
        String carrier=task(BASE.minusMinutes(90),"PENDING",root);
        int minute=0;
        for(String terminal:List.of("SKIPPED","COMPLETED","CANCELLED")) {
            task(BASE.minusHours(4).plusMinutes(minute++),terminal,null);
        }
        alerts.scanMissedDoses(BASE.minusMinutes(30));
        assertEquals(1,alerts("MISSED_DOSE_WARNING",root));
        alerts.scanMissedDoses(BASE);
        assertEquals("MISSED",status(carrier));
        assertEquals(1,count("SELECT COUNT(*) FROM medication_records"));
    }

    @Test
    void ownerFollowsOneClockWhileSingleMissedDoseStaysPrivateFromFamily() {
        prefs.updateRules(a,90,120,true,false,false,10,2);
        User caregiver=user();
        channel(caregiver.getId(),30,60);
        family(caregiver.getId(),false);
        jdbc.update("UPDATE user_reminder_channels SET care_alerts_enabled=TRUE WHERE user_id=?",caregiver.getId());
        String id=task(BASE,"PENDING",null);
        alerts.scanMissedDoses(BASE.plusMinutes(60));
        assertEquals(0,count("SELECT COUNT(*) FROM user_notifications"));
        alerts.scanMissedDoses(BASE.plusMinutes(109));
        assertEquals(1,jdbc.update("UPDATE user_notifications SET read_at=CURRENT_TIMESTAMP"));
        alerts.scanMissedDoses(BASE.plusMinutes(120));
        assertEquals("PENDING",status(id));
        alerts.scanMissedDoses(BASE.plusMinutes(139));
        alerts.scanMissedDoses(BASE.plusMinutes(150));
        assertEquals("MISSED",status(id));
        assertEquals(1,count("SELECT COUNT(*) FROM user_notifications WHERE user_id=? AND title='系统标记漏服' AND read_at IS NULL",a.getId()));
        assertEquals(0,count("SELECT COUNT(*) FROM user_notifications WHERE user_id=?",caregiver.getId()));
        assertEquals(1,streakCount());
        assertEquals(0,streak2Alerts(caregiver.getId()));
    }

    @Test
    void twoAutomaticNoticesLeaveNoThirdManualPostponement() {
        prefs.updateRules(a,90,120,true,false,true,10,2);
        var due=LocalDateTime.now().minusMinutes(21).withNano(0);
        String id=task(due,"PENDING",null);
        alerts.scanMissedDoses(due.plusMinutes(10));
        alerts.scanMissedDoses(due.plusMinutes(20));
        assertEquals(2,prefs.sentSnoozes(id));
        var error=assertThrows(com.example.medremind.exception.BusinessException.class,()->
            reminderService.act(a,id,new ReminderDtos.ActionRequest("POSTPONED",5,null,null)));
        assertTrue(error.getMessage().contains("已延后 2 次"));
        assertEquals("PENDING",status(id));
    }

    @Test
    void migrationDoesNotRetroactivelyMarkOldDoses() {
        String id=task(BASE.minusDays(2),"PENDING",null);
        jdbc.update("INSERT INTO reminder_rule_exclusions SELECT id,scheduled_at FROM reminder_tasks WHERE id=?",id);
        alerts.scanMissedDoses(BASE);
        assertEquals("PENDING",status(id));
        assertEquals(0,userAlerts(a));
        assertEquals(0,count("SELECT COUNT(*) FROM medication_records"));
        jdbc.update("UPDATE reminder_tasks SET scheduled_at=? WHERE id=?",Timestamp.valueOf(BASE.minusHours(1)),id);
        alerts.scanMissedDoses(BASE);
        assertEquals("PENDING",status(id));
        alerts.scanMissedDoses(BASE.plusMinutes(30));
        assertEquals("MISSED",status(id));
    }
}
