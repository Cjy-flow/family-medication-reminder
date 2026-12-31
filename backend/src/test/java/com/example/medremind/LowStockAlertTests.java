package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.service.ReminderAlertService;
import com.example.medremind.service.SmsGateway;
import com.example.medremind.service.WeChatReminderClient;
import com.example.medremind.service.WeChatService;
import com.example.medremind.service.ReminderDispatch;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import com.example.medremind.service.PlanInventoryService.Box;
import com.example.medremind.service.PlanInventoryService.Edit;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.dto.ReminderDtos;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分盒库存、时点缺口、低库存及有效期预警。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:lowstock;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.quartz.auto-startup=false",
    "app.reminder.low-stock-days=3"
})
@Sql("/isolation-schema.sql")
class LowStockAlertTests {

    @Autowired JdbcTemplate jdbc;
    @Autowired ReminderAlertService alerts;
    @Autowired com.example.medremind.service.NotificationService notifications;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @MockitoBean SmsGateway sms;
    @MockitoBean WeChatReminderClient client;
    @MockitoBean WeChatService wechat;
    @Autowired ReminderDispatch dispatch;

    User owner;
    String profileId;
    String medicineId;

    @BeforeEach
    void prepare() {
        when(client.templateId()).thenReturn("");
        for (String table : List.of("reminder_deliveries","profile_medicines", "low_stock_latches", "reminder_alerts", "medication_records", "reminder_tasks",
            "user_notifications", "user_reminder_channels", "care_authorizations", "family_relations",
            "medication_plans", "medication_profiles", "medicine_categories", "medicines")) {
            jdbc.update("DELETE FROM " + table);
        }
        if (!roles.existsById("USER")) roles.save(new Role("USER", "USER"));
        owner = user("余量测试用户");
        jdbc.update("INSERT INTO user_reminder_channels(user_id) VALUES(?)", owner.getId());
        profileId = profile(owner.getId());

        String category = UUID.randomUUID().toString();
        medicineId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO medicine_categories(id,category_type,status,active_version) VALUES(?,'OTC','ACTIVE',1)", category);
        jdbc.update("INSERT INTO medicines(id,generic_name,display_name,category_id,category_version,status,created_by) VALUES(?,?,?,?,1,'PUBLISHED',?)",
            medicineId, "余量测试药", "余量测试药", category, owner.getId());
    }

    private User user(String name) {
        String id = UUID.randomUUID().toString();
        User u = new User(id, "stock_" + id.substring(0, 8), encoder.encode("TestPassword123"), name);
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

    /** 每日两次、每次 1 片：remaining=6 恰好 3 天 */
    private String plan(double remaining, double dose, String rule, boolean paused) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,
                                        paused_at,dosage_text,frequency_text,source_type,start_date,end_date,
                                        schedule_rule,remaining_quantity,dose_amount,quantity_unit)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,?,?,?,'SELF_OTC',?,?,?,?,?,'片')
            """, id, profileId, medicineId, owner.getId(),
            paused ? Timestamp.valueOf(LocalDateTime.now()) : null,
            "每次 " + (int) dose + " 片", "每日两次",
            Date.valueOf(LocalDate.now().minusDays(1)), Date.valueOf(LocalDate.now().plusDays(30)),
            rule, BigDecimal.valueOf(remaining), BigDecimal.valueOf(dose));
        return id;
    }

    @Autowired com.example.medremind.service.StatisticsService stats;
    @Test void reportReadsCorrectedAmountAndIgnoresVoidedRecord() {
        String plan=plan(6,1,"{}",false);
        var at=LocalDate.now().atTime(8,0);
        String date=at.toLocalDate().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES ('test-dose',?,?,'COMPLETED')",plan,at);
        jdbc.update("INSERT INTO medication_records(id,reminder_task_id,actor_id,action,actual_at,actual_quantity,actual_unit) VALUES ('test-record','test-dose',?,'TAKEN',?,1.5,'片')",
            owner.getId(),at.plusMinutes(30));
        var r=stats.statistics(owner,profileId,date,date,null);
        assertEquals(1,r.summary().onTime());
        assertEquals(0,r.plans().get(0).consumed().compareTo(new BigDecimal("1.5")));
        jdbc.update("UPDATE medication_records SET actual_quantity=0.5,action='PARTIAL' WHERE id='test-record'");
        var updated=stats.statistics(owner,profileId,date,date,null);
        assertEquals(0,updated.summary().onTime());
        assertEquals(1,updated.summary().partial());
        assertEquals(0,updated.plans().get(0).consumed().compareTo(new BigDecimal("0.5")));
        jdbc.update("UPDATE medication_records SET voided_at=CURRENT_TIMESTAMP WHERE id='test-record'");
        jdbc.update("UPDATE reminder_tasks SET status='PENDING' WHERE id='test-dose'");
        var after=stats.statistics(owner,profileId,date,date,null);
        assertEquals(0,after.summary().taken());
        assertEquals(0,after.plans().get(0).consumed().signum());
    }

    private int lowStockAlerts() {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM reminder_alerts WHERE alert_type = 'LOW_STOCK'", Integer.class);
        return n == null ? 0 : n;
    }

    private void subscribeOnce() {
        when(client.templateId()).thenReturn("template");
        when(wechat.realConfigured()).thenReturn(true);
        when(wechat.code2session("test-code",null)).thenReturn(new WeChatService.Session("synthetic",null,false));
        dispatch.subscribe(owner,"test-code","template");
    }

    private int deliveries(String channel, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM reminder_deliveries WHERE channel=? AND status=?",
            Integer.class,channel,status);
    }

    @Test
    void oneConsentOneRequestEvenAfterRepeatedScans() {
        subscribeOnce();
        plan(2,1,"{}",false);
        alerts.scanLowStock(LocalDate.now());
        alerts.scanLowStock(LocalDate.now());
        assertEquals(1,deliveries("SMS_DEMO","SIMULATED"));
        assertEquals(1,deliveries("WECHAT","PENDING"));
        dispatch.flushWeChat();
        dispatch.flushWeChat();
        verify(client,times(1)).send(eq("synthetic"),eq("低库存预警"),any());
        assertEquals(1,deliveries("WECHAT","ACCEPTED"));
        assertEquals(0,jdbc.queryForObject("SELECT subscribe_credits FROM user_reminder_channels WHERE user_id=?",
            Integer.class,owner.getId()));
    }

    @Test
    void restockResolvesQueuedWarningWithoutSpendingTheSubscription() {
        subscribeOnce();
        String id=plan(2,1,"{}",false);
        alerts.scanLowStock(LocalDate.now());
        jdbc.update("UPDATE medication_plans SET remaining_quantity=50 WHERE id=?",id);
        alerts.scanLowStock(LocalDate.now());
        dispatch.flushWeChat();
        assertEquals(1,deliveries("WECHAT","SKIPPED"));
        verify(client,never()).send(any(),any(),any());
        jdbc.update("UPDATE medication_plans SET remaining_quantity=4 WHERE id=?",id);
        alerts.scanLowStock(LocalDate.now());
        dispatch.flushWeChat();
        assertEquals(1,deliveries("WECHAT","ACCEPTED"));
    }

    @Test
    void cancellingAndResubscribingDoesNotReleaseOldMessages() {
        subscribeOnce();
        plan(2,1,"{}",false);
        alerts.scanLowStock(LocalDate.now());
        dispatch.cancel(owner);
        subscribeOnce();
        dispatch.flushWeChat();
        verify(client,never()).send(any(),any(),any());
        assertEquals(1,deliveries("WECHAT","SKIPPED"));
    }

    @Test
    void lateRecordingSkipsQueuedWarningAndFailedSendIsNotReportedAsSuccess() {
        subscribeOnce();
        String id=plan(20,1,"{}",false);
        String task=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,status,scheduled_at) VALUES(?,?,'PENDING',?)",
            task,id,Timestamp.valueOf(LocalDateTime.now().minusMinutes(91)));
        alerts.scanMissedDoses(LocalDateTime.now());
        jdbc.update("UPDATE reminder_tasks SET status='COMPLETED' WHERE id=?",task);
        dispatch.flushWeChat();
        verify(client,never()).send(any(),any(),any());
        assertEquals(1,deliveries("WECHAT","SKIPPED"));
        plan(1,1,"{}",false);
        when(client.send(any(),any(),any())).thenReturn(43101);
        alerts.scanLowStock(LocalDate.now());
        dispatch.flushWeChat();
        dispatch.flushWeChat();
        verify(client,times(1)).send(any(),any(),any());
        assertEquals(1,deliveries("WECHAT","FAILED"));
        assertEquals(0,deliveries("WECHAT","ACCEPTED"));
    }

    @Test
    void thresholdIsInclusiveAndOnlyRearmsAboveTheThreshold() {
        String plan = plan(5, 1, "{}", false);
        LocalDate today = LocalDate.of(2026, 12, 13);
        alerts.scanLowStock(today);
        alerts.scanLowStock(today.plusDays(1));
        assertEquals(1, lowStockAlerts());

        jdbc.update("UPDATE medication_plans SET remaining_quantity=10 WHERE id=?", plan);
        alerts.scanLowStock(today.plusDays(1));
        jdbc.update("UPDATE medication_plans SET remaining_quantity=5 WHERE id=?", plan);
        alerts.scanLowStock(today.plusDays(1));
        assertEquals(2, lowStockAlerts());
    }

    @Test
    void expiryWarnsAtInclusiveBoundaryAndTransitionsOnceToExpired() {
        String plan = plan(20, 1, "{}", false);
        LocalDate expiry = LocalDate.of(2026, 12, 31);
        jdbc.update("UPDATE medication_plans SET expiry_date=? WHERE id=?", Date.valueOf(expiry), plan);
        alerts.scanExpiring(expiry.minusDays(31));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts", Integer.class));
        alerts.scanExpiring(expiry.minusDays(30));
        alerts.scanExpiring(expiry);
        alerts.scanExpiring(expiry.plusDays(1));
        alerts.scanExpiring(expiry.plusDays(2));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRY'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRED'", Integer.class));
    }

    @Test
    void separateBatchesOfTheSameMedicineKeepTheirOwnExpiryState() {
        LocalDate today = LocalDate.of(2026, 12, 14);
        for (int offset : List.of(-1, 20)) {
            jdbc.update("""
                INSERT INTO profile_medicines (id,profile_id,medicine_id,display_name,batch_no,expiry_date,status,created_by)
                VALUES (?,?,?,?,?,?,'ACTIVE',?)
                """, UUID.randomUUID().toString(), profileId, medicineId, "同名批次测试", "batch" + offset,
                Date.valueOf(today.plusDays(offset)), owner.getId());
        }
        alerts.scanExpiring(today);
        alerts.scanExpiring(today);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRED'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRY'", Integer.class));
    }

    @Test
    void enoughStockIsSilent() {
        plan(100, 1, "{\"times\":[\"08:00\",\"20:00\"],\"intervalDays\":1}", false);
        alerts.scanLowStock(LocalDate.of(2026, 12, 13));
        assertEquals(0, lowStockAlerts());
    }

    @Test
    void pausedPlanStillTracksExistingPhysicalStock() {
        plan(2, 1, "{\"times\":[\"08:00\",\"20:00\"],\"intervalDays\":1}", true);
        alerts.scanLowStock(LocalDate.of(2026, 12, 13));
        assertEquals(1, lowStockAlerts());
    }

    @Test
    void intervalDaysReducesDailyUsage() {
        // 每 2 天一次、每次 1 片：6 片可用 12 天，不应触发
        plan(6, 1, "{\"times\":[\"08:00\"],\"intervalDays\":2}", false);
        alerts.scanLowStock(LocalDate.of(2026, 12, 13));
        assertEquals(0, lowStockAlerts());
    }

    @Test
    void missingRemainingQuantityIsNotGuessed() {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO medication_plans(id,profile_id,medicine_id,created_by,status,deleted_at,reminder_enabled,
                                        dosage_text,frequency_text,source_type,start_date,schedule_rule)
            VALUES(?,?,?,?,'ACTIVE',NULL,1,?,?,'SELF_OTC',?,'{"times":["08:00"],"intervalDays":1}')
            """, id, profileId, medicineId, owner.getId(), "每次 1 片", "每日一次", Date.valueOf(LocalDate.now()));
        alerts.scanLowStock(LocalDate.of(2026, 12, 13));
        assertEquals(0, lowStockAlerts(), "没有剩余量的历史计划不应猜测");
    }

    @Test
    void zeroRemainingIsAlerted() {
        plan(0, 1, "{\"times\":[\"08:00\"],\"intervalDays\":1}", false);
        alerts.scanLowStock(LocalDate.of(2026, 12, 13));
        assertEquals(1, lowStockAlerts());
    }
    @Autowired com.example.medremind.service.ReminderService service;
    @Autowired com.example.medremind.repository.PlanHistoryRepository history;
    @Autowired com.example.medremind.service.PlanInventoryService stock;

    private String pending(String planId, LocalDateTime time) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO reminder_tasks(id,plan_id,scheduled_at,status) VALUES(?,?,?,'PENDING')",id,planId,time);
        return id;
    }

    private Box box(String id, String qty, LocalDate expiry) {
        return new Box(id,new BigDecimal(qty),"片",expiry,false,null,false);
    }

    private void save(String id,long revision,Box... rows) {
        service.inventory(owner,id,profileId,medicineId,new Edit(revision,List.of(rows),BigDecimal.ONE,"片",false));
    }

    @Test
    void sameDrugSeparatePlansDraftReadRestockAndRearm() {
        var today = LocalDate.now();
        String a = plan(10,1,"{}",false), b = plan(11,1,"{}",false);
        jdbc.update("UPDATE medication_plans SET dose_unit='片' WHERE id=?",a);
        var beforeB = jdbc.queryForMap("SELECT * FROM medication_plans WHERE id=?",b);
        pending(a,today.plusDays(1).atTime(8,0));
        pending(a,today.plusDays(2).atTime(8,0));
        var draft = new Edit(0L,List.of(box(a,"4",null)),null,null,true);
        service.inventory(owner,a,profileId,medicineId,draft);
        assertEquals(draft,service.inventory(owner,a,profileId,medicineId,null).get("draft"));
        assertThrows(BusinessException.class, () -> save(a,0,box(a,"4",null)));
        assertThrows(BusinessException.class, () -> service.inventory(owner,a,profileId,b,null));
        assertThrows(BusinessException.class, () -> service.inventory(user("无权限"),a,profileId,medicineId,null));
        save(a,0,box(a,"4",today));
        var old = stock.boxes(stock.lock(a)).get(0);
        assertThrows(BusinessException.class, () -> save(a,0,old));
        assertThrows(BusinessException.class, () -> save(b,0,old));
        save(a,1,box(old.id(),"3",today),box(null,"0.5",today.plusDays(5)));
        var rows = stock.boxes(stock.lock(a));
        assertEquals(2,rows.size());
        assertEquals(old.id(),rows.get(0).id());
        assertEquals(today,rows.get(0).expiryDate());
        assertEquals(0,new BigDecimal("3.5").compareTo(stock.lock(a).remaining()));
        assertEquals(medicineId,history.plan(profileId,a).get("medicineId"));
        var issue = stock.issues(a).get(0);
        assertTrue(issue.title().contains("有效库存不足"));
        assertEquals(today.plusDays(1),issue.firstShortDate());
        assertEquals(0,new BigDecimal("1.5").compareTo(issue.amount()));
        assertEquals("片",issue.unit());
        notifications.markAllRead(owner);
        var inbox = notifications.list(owner).items();
        assertTrue(!inbox.isEmpty());
        notifications.deleteBatch(owner, inbox.stream().map(n -> n.id()).toList());
        assertTrue(notifications.list(owner).items().isEmpty());
        alerts.scanLowStock(today);
        assertEquals(1,stock.issues(a).size());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='STOCK_GAP'",Integer.class));
        save(a,2,rows.get(0),rows.get(1),box(null,"1.5",today.plusDays(2)));
        assertTrue(stock.issues(a).isEmpty());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE title LIKE '已解除%'",Integer.class));
        assertEquals(beforeB,jdbc.queryForMap("SELECT * FROM medication_plans WHERE id=?",b));
        assertEquals(0,stock.boxes(stock.lock(b)).size());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM medication_plans",Integer.class));
        var after = stock.boxes(stock.lock(a));
        save(a,3,box(old.id(),"0",today),box(after.get(1).id(),"0",today.plusDays(2)),after.get(2));
        assertTrue(stock.issues(a).stream().anyMatch(it->it.title().contains("库存量不足")));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='STOCK_GAP'",Integer.class));
    }

    @Test
    void simultaneousConfirmationsWriteOneRecordAndDeductOneUnit() throws Exception {
        String id = plan(5,1,"{}",false);
        jdbc.update("UPDATE medication_plans SET dose_unit='片' WHERE id=?",id);
        String task = pending(id,LocalDateTime.now().minusMinutes(2));
        save(id,0,box(id,"5",LocalDate.now().plusDays(2)));
        var request = new ReminderDtos.ActionRequest("TAKEN",null,null,null,BigDecimal.ONE,"片");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> attempt = () -> {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS);
            try { service.act(owner,task,request); return 1; }
            catch (BusinessException alreadyHandled) { return 0; }
        };
        try {
            var a = pool.submit(attempt);
            var b = pool.submit(attempt);
            assertEquals(1,a.get(15,java.util.concurrent.TimeUnit.SECONDS)+b.get(15,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=? AND voided_at IS NULL",
                Integer.class,task));
            assertEquals("4.00",stock.boxes(stock.lock(id)).get(0).quantity().toPlainString());
        } finally { pool.shutdownNow(); }
    }

    @Test
    void actualIntakeUsesOnlyMatchingValidBoxesAndReversesExactlyOnce() {
        String a = plan(5,1,"{}",false);
        jdbc.update("UPDATE medication_plans SET dose_unit='片' WHERE id=?",a);
        var today = LocalDate.now();
        String task = pending(a,LocalDateTime.now().minusMinutes(2));
        save(a,0,box(a,"2",today.minusDays(1)),box(null,"0.5",today),box(null,"2",today.plusDays(3)),
            new Box(null,BigDecimal.ONE,"袋",today.plusDays(4),false,null,false));
        var request = new ReminderDtos.ActionRequest("TAKEN",null,null,null,BigDecimal.ONE,"片");
        service.act(owner,task,request);
        assertTrue(service.detail(owner,task).canCorrect());
        assertThrows(BusinessException.class,()->service.act(owner,task,request));
        var rows = stock.boxes(stock.lock(a));
        assertEquals(List.of("2.00","0.00","1.50","1.00"),rows.stream().map(b->b.quantity().toPlainString()).toList());
        service.correctIntake(owner,task,new ReminderDtos.CorrectIntakeRequest(false,new BigDecimal("0.25"),"片"));
        assertEquals("0.25",stock.boxes(stock.lock(a)).get(1).quantity().toPlainString());
        for (int n=0;n<2;n++) service.correctIntake(owner,task,new ReminderDtos.CorrectIntakeRequest(true,null,null));
        assertEquals(List.of("2.00","0.50","2.00","1.00"),stock.boxes(stock.lock(a)).stream().map(b->b.quantity().toPlainString()).toList());
    }

    @Test
    void shortageUsesFefoAndUnknownUnitsNeverInventSupply() {
        String id=plan(2,1,"{}",false);
        var today=LocalDate.now();
        jdbc.update("UPDATE medication_plans SET dose_unit='片' WHERE id=?",id);
        pending(id,today.atTime(8,0));
        pending(id,today.plusDays(1).atTime(8,0));
        save(id,0,box(id,"1",today.plusDays(1)),box(null,"1",today));
        assertTrue(stock.issues(id).isEmpty());
        var rows=stock.boxes(stock.lock(id));
        assertEquals(2,rows.size());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRY'",Integer.class));
        alerts.scanExpiring(today);
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='EXPIRY'",Integer.class));
        var bag=new Box(null,BigDecimal.valueOf(5),"袋",today.plusDays(2),true,BigDecimal.TEN,true);
        assertThrows(BusinessException.class,()->save(id,1,rows.get(0),rows.get(1),bag));
        save(id,1,rows.get(0),box(rows.get(1).id(),"0",today.plusDays(1)),
            new Box(null,BigDecimal.ONE,"袋",today.plusDays(2),true,BigDecimal.TEN,true));
        assertTrue(stock.issues(id).stream().anyMatch(it->it.title().contains("库存量不足") && it.amount().intValue()==1));
        jdbc.update("UPDATE medication_plans SET dose_unit='毫升' WHERE id=?",id);
        alerts.scanStockPlan(id,today);
        assertTrue(stock.issues(id).stream().anyMatch(it->it.kind().equals("STOCK_GAP")));
    }
}
