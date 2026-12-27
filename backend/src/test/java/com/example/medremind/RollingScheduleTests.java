package com.example.medremind;

import com.example.medremind.service.ReminderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 长期计划滚动补生成集成测试：直接调用带参入口注入固定时间，不依赖 Quartz。
 * 造数走 JdbcTemplate，贴合生产 SQL 的列口径。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:rollingsched;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class RollingScheduleTests {

    private static final LocalDate START = LocalDate.of(2026, 9, 19);
    /** 第 5 天：7 天窗口的末端只剩 1 天，应该触发补生成 */
    private static final LocalDateTime DAY5 = LocalDateTime.of(2026, 9, 24, 0, 30);

    @Autowired JdbcTemplate jdbc;
    @Autowired ReminderService reminders;

    String profileId;
    String medicineId;

    @BeforeEach
    void prepare() {
        for (String table : List.of("reminder_tasks", "medication_plans", "medication_profiles",
            "medicines", "medicine_categories")) {
            jdbc.update("DELETE FROM " + table);
        }
        profileId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_profiles(id,display_name,status)
            VALUES(?,?, 'ACTIVE')
            """, profileId, "滚动测试档案");
        String category = UUID.randomUUID().toString();
        medicineId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status) VALUES(?,?,?,?,1,'PUBLISHED')",
            medicineId, "滚动测试药", "滚动测试药", category);
    }

    /** durationDays=0 为长期计划；end_date 按创建时的 7 天窗口写入 */
    private String plan(int durationDays) {
        String id = UUID.randomUUID().toString();
        LocalDate end = START.plusDays(durationDays > 0 ? durationDays - 1 : 6);
        String rule = "{\"times\":[\"08:00\"],\"intervalDays\":1,\"durationDays\":" + durationDays + "}";
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,
                                         start_date,end_date,schedule_rule,frequency_text)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,?,?,?,'每日 1 次')
            """, id, profileId, medicineId, UUID.randomUUID().toString(),
            java.sql.Date.valueOf(START), java.sql.Date.valueOf(end), rule);
        return id;
    }

    private void seed(String planId, int days) {
        for (int i = 0; i < days; i++) {
            jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,'PENDING')",
                UUID.randomUUID().toString(), planId,
                Timestamp.valueOf(LocalDateTime.of(START.plusDays(i), java.time.LocalTime.of(8, 0))));
        }
    }

    private int count(String planId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=?", Integer.class, planId);
        return n == null ? 0 : n;
    }

    private boolean has(String planId, LocalDateTime at) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM reminder_tasks WHERE plan_id=? AND scheduled_at=?",
            Integer.class, planId, Timestamp.valueOf(at));
        return n != null && n > 0;
    }

    /** 第 5 天触发：补出第 8..14 天的任务，并把 end_date 推到新窗口末端。 */
    @Test
    void extendsWindowWhenLessThanThreeDaysLeft() {
        String plan = plan(0);
        seed(plan, 7);
        assertEquals(7, count(plan));

        int extended = reminders.rollingExtend(DAY5);

        assertEquals(1, extended);
        assertEquals(14, count(plan));
        assertTrue(has(plan, LocalDateTime.of(START.plusDays(8), java.time.LocalTime.of(8, 0))));
        assertEquals(java.sql.Date.valueOf(START.plusDays(13)),
            jdbc.queryForObject("SELECT end_date FROM medication_plans WHERE id=?", java.sql.Date.class, plan));
    }

    /** 同一天/次日重复触发都不产生重复 reminder_tasks。 */
    @Test
    void repeatedTriggerDoesNotDuplicateTasks() {
        String plan = plan(0);
        seed(plan, 7);

        assertEquals(1, reminders.rollingExtend(DAY5));
        assertEquals(0, reminders.rollingExtend(DAY5));
        assertEquals(0, reminders.rollingExtend(DAY5.plusDays(1)));

        assertEquals(14, count(plan));
    }

    /** 有固定疗程（durationDays>0）的计划不参与滚动，哪怕末端只剩 1 天。 */
    @Test
    void fixedCoursePlanUntouched() {
        String plan = plan(14);
        seed(plan, 7);

        assertEquals(0, reminders.rollingExtend(DAY5));
        assertEquals(7, count(plan));
    }

    /** 窗口已全部过期时从今天重开，但今天已过的时间点不补。 */
    @Test
    void expiredMomentsNotBackfilled() {
        String plan = plan(0);
        seed(plan, 5);   // 最后一天是 START+4，相对 DAY5 已是过去
        LocalDateTime noon = DAY5.withHour(12);

        assertEquals(1, reminders.rollingExtend(noon));

        assertFalse(has(plan, LocalDateTime.of(DAY5.toLocalDate(), java.time.LocalTime.of(8, 0))));
        assertTrue(has(plan, LocalDateTime.of(DAY5.toLocalDate().plusDays(1), java.time.LocalTime.of(8, 0))));
        assertEquals(11, count(plan));   // 5 条历史 + 新窗口 6 条（今天 08:00 已过）
    }
}
