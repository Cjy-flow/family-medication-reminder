package com.example.medremind.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class ReminderAlertService {
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final ReminderPreferenceService prefs;
    private final PlanInventoryService inventory;
    private final ReminderDispatch dispatch;
    private final TransactionTemplate tx;

    public ReminderAlertService(JdbcTemplate jdbc, NotificationService notifications,
                                PlatformTransactionManager manager, ReminderPreferenceService prefs, PlanInventoryService inventory, ReminderDispatch dispatch) {
        this.dispatch = dispatch;
        this.inventory = inventory;
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.prefs = prefs;
        this.tx = new TransactionTemplate(manager);
    }

    public void scanMissedDoses() { scanMissedDoses(LocalDateTime.now()); }

    public void scanMissedDoses(LocalDateTime now) {
        // 手工延后最多两次，所有规则仍以最初剂次的时点为准。
        record Dose(String id, String root, String profile, String medicine, String name,
                    LocalDateTime due, LocalDateTime carrier, String plan, int manualCount) { }
        var rows = jdbc.query("""
            SELECT t.id, COALESCE(r2.id,r1.id,t.id), p.profile_id, m.display_name, pr.display_name,
                   COALESCE(r2.scheduled_at,r1.scheduled_at,t.scheduled_at), t.scheduled_at, p.id,
                   CASE WHEN r2.id IS NOT NULL THEN 2 WHEN r1.id IS NOT NULL THEN 1 ELSE 0 END
              FROM reminder_tasks t
              LEFT JOIN reminder_tasks r1 ON r1.id=t.source_task_id
              LEFT JOIN reminder_tasks r2 ON r2.id=r1.source_task_id
              JOIN medication_plans p ON p.id=t.plan_id AND p.status='ACTIVE'
                 AND p.deleted_at IS NULL AND p.care_pending=0 AND p.reminder_enabled=1 AND p.paused_at IS NULL
              JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
              JOIN medicines m ON m.id=p.medicine_id
             WHERE t.status='PENDING'
               AND NOT EXISTS (SELECT 1 FROM reminder_rule_exclusions x WHERE x.task_id=t.id AND x.scheduled_at=t.scheduled_at)
               AND COALESCE(r2.scheduled_at,r1.scheduled_at,t.scheduled_at)<=?
            """, (rs, index) -> new Dose(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toLocalDateTime(),
                rs.getTimestamp(7).toLocalDateTime(), rs.getString(8),rs.getInt(9)), Timestamp.valueOf(now));
        for (Dose dose : rows) tx.executeWithoutResult(status -> {
            if (jdbc.queryForList("""
                SELECT t.id FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
                 WHERE t.id=? AND t.status='PENDING' AND p.status='ACTIVE' AND p.paused_at IS NULL
                   AND p.deleted_at IS NULL AND p.care_pending=0 AND p.reminder_enabled=1 AND t.scheduled_at=? FOR UPDATE
                """, String.class, dose.id(), Timestamp.valueOf(dose.carrier())).isEmpty()) return;
            Integer terminal = jdbc.queryForObject("""
                SELECT COUNT(*) FROM medication_records WHERE reminder_task_id=? AND voided_at IS NULL
                  AND action IN ('TAKEN','PARTIAL','SKIPPED','MISSED')
                """, Integer.class, dose.id());
            if (terminal != null && terminal > 0) return;
            long elapsed = java.time.Duration.between(dose.due(), now).toMinutes();
            String executor = prefs.executor(dose.profile());
            if (executor == null) return;
            var rules = prefs.alertsFor(executor);
            int warning = prefs.warningMinutesForUser(executor);
            String link = "/reminders/" + dose.id();
            // 记录原剂次首次真正写入站内预警的时间。扫描延迟、换设置或手动延后都不能缩短 30 分钟。
            Timestamp sent = jdbc.queryForObject("""
                SELECT MIN(created_at) FROM reminder_alerts
                 WHERE alert_type='MISSED_DOSE_WARNING' AND dedupe_key=?
                """, Timestamp.class, dose.root());
            if (sent == null && elapsed < warning) {
                if (!rules.snooze()) return;
                long n = Math.min(rules.count(), elapsed / rules.interval());
                long offset = n * rules.interval();
                // 与手动延后同一时刻只由到点任务发送。已过的更早时段不追发。
                if (n < 1 || offset >= warning || !dose.due().plusMinutes(offset).isAfter(dose.carrier())
                    || dose.manualCount()+prefs.sentSnoozes(dose.root()) >= ReminderPreferenceService.MAX_SNOOZE) return;
                // 首次预警仍只通知档案执行人，授权照护人只在连续两次漏服后收到家属预警。
                alert(dose.profile(),executor,"SNOOZE",dose.root()+"|"+offset,"稍后提醒："+dose.medicine(),
                    "「"+dose.name()+"」原定 "+dose.due()+" 的服药尚无记录。",link,now);
                return;
            }
            // 尚未记录服用预警只发给执行人本人；家属只在连续两次漏服后按开题要求收到预警。
            if (sent == null && rules.doseWarning()) {
                alert(dose.profile(),executor,"MISSED_DOSE_WARNING",dose.root(),"尚未记录服用："+dose.medicine(),
                    "「"+dose.name()+"」原定 "+dose.due()+" 的服药尚无记录。请核对实际情况。",link,now);
                return;
            }
            // 全部关闭通知时不发消息，仍按预定时间标记，补记规则不变。
            LocalDateTime start = sent == null ? dose.due().plusMinutes(warning) : sent.toLocalDateTime();
            if (!now.isBefore(start.plusMinutes(ReminderPreferenceService.AFTER_WARNING))) {
                int marked = jdbc.update("UPDATE reminder_tasks SET status='MISSED' WHERE id=? AND status='PENDING'", dose.id());
                if (marked != 1) return;
                jdbc.update("""
                    INSERT INTO medication_records(id,reminder_task_id,action,medicine_name,actor_id,actor_role,actual_at,note)
                    VALUES (?,?,'MISSED',?,?,'SYSTEM',?,'系统标记漏服')
                    """, UUID.randomUUID().toString(), dose.id(), dose.medicine(),
                    com.example.medremind.domain.SystemActor.USER_ID, Timestamp.valueOf(now));
                if (rules.doseWarning()) {
                    alert(dose.profile(),executor,"MISSED_DOSE_MARKED",dose.root(),"系统标记漏服",
                        "「"+dose.name()+"」原定 "+dose.due()+" 的 "+dose.medicine()+" 仍无记录，可核对后补记。",link,now);
                }
                recordMissedDose(dose.profile(), dose.plan(), dose.id(), dose.medicine(), now);
                scanStockPlan(dose.plan(), now.toLocalDate());
            }
        });
    }

    /**
     * 记录一次漏服并维护同一档案、同一用药计划的连续漏服次数。
     * 开题要求连续两次漏服时才向授权照护人预警：单次漏服只影响执行人，
     * 第二次连续漏服才通知已获 VIEW_REMINDERS 授权并主动开启照护预警的家属。
     */
    public void recordMissedDose(String profileId, String planId, String taskId, String medicineName, LocalDateTime now) {
        jdbc.update("""
            INSERT IGNORE INTO missed_dose_streaks(profile_id,plan_id,streak_count,last_missed_at,family_notified_2x_at)
            VALUES(?,?,0,NULL,NULL)
            """, profileId, planId);
        if (refreshStreak(profileId, planId)) notifyFamilyMissedStreak(profileId, planId, taskId, medicineName, now);
    }

    // 只有新标记漏服时允许发通知。补记较早时点不能抹掉后续仍然连续的漏服。
    boolean refreshStreak(String profileId, String planId) {
        var rows = jdbc.queryForList("""
            SELECT family_notified_2x_at FROM missed_dose_streaks
             WHERE profile_id=? AND plan_id=? FOR UPDATE
            """, profileId, planId);
        if (rows.isEmpty()) return false;
        var history = jdbc.queryForList("""
            SELECT t.status, COALESCE(r2.scheduled_at,r1.scheduled_at,t.scheduled_at) AS due_at
              FROM reminder_tasks t
              LEFT JOIN reminder_tasks r1 ON r1.id=t.source_task_id
              LEFT JOIN reminder_tasks r2 ON r2.id=r1.source_task_id
             WHERE t.plan_id=? AND t.status IN ('MISSED','COMPLETED','SKIPPED','PENDING')
             ORDER BY due_at DESC,t.id DESC FOR UPDATE
            """, planId);
        int count = 0;
        Object last = null;
        for (var row : history) {
            if (count == 0 && "PENDING".equals(row.get("status"))) continue;
            if (!"MISSED".equals(row.get("status"))) break;
            if (count++ == 0) last = row.get("due_at");
        }
        jdbc.update("""
            UPDATE missed_dose_streaks SET streak_count=?, last_missed_at=?,
                   family_notified_2x_at=CASE WHEN ? < 2 THEN NULL ELSE family_notified_2x_at END
             WHERE profile_id=? AND plan_id=?
            """, count, last, count, profileId, planId);
        return count >= 2 && rows.get(0).get("family_notified_2x_at") == null;
    }

    private void notifyFamilyMissedStreak(String profileId, String planId, String taskId,
                                          String medicineName, LocalDateTime now) {
        String executor = prefs.executor(profileId);
        Set<String> caregivers = recipients(profileId);
        if (executor != null) caregivers.remove(executor);
        if (caregivers.isEmpty()) return;
        String profileName = jdbc.queryForList("SELECT display_name FROM medication_profiles WHERE id=?",
            String.class, profileId).stream().findFirst().orElse("用药档案");
        String title = "连续两次漏服：" + medicineName;
        String body = "「" + profileName + "」的「" + medicineName + "」已连续 2 次漏服，请及时联系并核对用药情况。";
        String key = profileId + "|" + planId + "|" + taskId + "|STREAK2";
        for (String user : caregivers) {
            alert(profileId, user, "FAMILY_MISSED_STREAK_2", key, title, body, "/reminders/" + taskId, now);
        }
        jdbc.update("""
            UPDATE missed_dose_streaks SET family_notified_2x_at=?
             WHERE profile_id=? AND plan_id=?
            """, Timestamp.valueOf(now), profileId, planId);
    }

    public void scanExpiring() { scanExpiring(LocalDate.now()); }

    public void scanExpiring(LocalDate today) { scanExpiring(today,null); }

    private void scanExpiring(LocalDate today, String onlyPlan) {
        record Entry(String id, String profile, LocalDate expiry, String medicine, String name, String source) { }
        var entries = jdbc.query("""
            SELECT b.id,p.profile_id,b.expiry_date,m.display_name,pr.display_name,'BOX'
              FROM plan_stock_boxes b JOIN medication_plans p ON p.id=b.plan_id AND p.medicine_id=b.medicine_id
              JOIN medicines m ON m.id=p.medicine_id JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
             WHERE p.care_pending=0 AND p.deleted_at IS NULL AND p.status='ACTIVE' AND b.quantity>0 AND (? IS NULL OR p.id=?)
            UNION ALL
            SELECT p.id,p.profile_id,p.expiry_date,m.display_name,pr.display_name,'PLAN'
              FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id
              JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
             WHERE p.care_pending=0 AND p.deleted_at IS NULL AND p.status='ACTIVE' AND p.expiry_date IS NOT NULL AND (? IS NULL OR p.id=?)
                   AND NOT EXISTS (SELECT 1 FROM plan_stock_boxes b WHERE b.plan_id=p.id)
                   AND (p.remaining_quantity IS NULL OR p.remaining_quantity>0)
            UNION ALL
            SELECT pm.id,pm.profile_id,pm.expiry_date,pm.display_name,pr.display_name,'MEDICINE'
              FROM profile_medicines pm JOIN medication_profiles pr ON pr.id=pm.profile_id AND pr.status='ACTIVE'
             WHERE pm.status='ACTIVE' AND pm.expiry_date IS NOT NULL AND ? IS NULL
            """, (rs, index) -> new Entry(rs.getString(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                rs.getString(4), rs.getString(5), rs.getString(6)),onlyPlan,onlyPlan,onlyPlan,onlyPlan,onlyPlan);
        for (Entry entry : entries) for (String user : recipients(entry.profile())) {
            boolean expired = entry.expiry().isBefore(today);
            if (!expired && entry.expiry().isAfter(today.plusDays(30))) continue;
            String title = (expired ? "已过期：" : "即将过期：") + entry.medicine();
            String key = ("MEDICINE".equals(entry.source()) ? "pm:" : "") + entry.id() + "|" + entry.expiry();
            tx.executeWithoutResult(status -> alert(entry.profile(), user, expired ? "EXPIRED" : "EXPIRY", key, title,
                "「" + entry.name() + "」的 " + entry.medicine() + " 到期日为 " + entry.expiry() + "。" + (expired ? "已过期库存不计入可用量，请按当地指引交正规回收点。" : ""),
                "/pages/profile-detail/profile-detail?id=" + entry.profile(), LocalDateTime.now()));
        }
    }

    public void scanLowStock() { scanLowStock(LocalDate.now()); }

    public void scanLowStock(LocalDate today) {
        for (String id : jdbc.queryForList("""
            SELECT p.id FROM medication_plans p JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
             WHERE p.care_pending=0 AND p.status='ACTIVE' AND p.deleted_at IS NULL AND (p.remaining_quantity IS NOT NULL
               OR EXISTS(SELECT 1 FROM plan_stock_boxes b WHERE b.plan_id=p.id))
            """, String.class)) scanStockPlan(id, today);
    }

    private static final String CHECK = "请按原处方核对需补充的药品、规格、剂型及有效期，不要仅凭同名替代。";

    public void inventoryChanged(String planId, LocalDate today) {
        scanStockPlan(planId,today);
        scanExpiring(today,planId);
    }

    public void scanStockPlan(String planId, LocalDate today) {
        tx.executeWithoutResult(status -> {
            var p = inventory.lock(planId);
            if (p == null) return;
            var rows = inventory.existing(p);
            var f = inventory.predict(p, rows, today);
            var users = recipients(p.profile());
            var limit = p.threshold()==null ? BigDecimal.valueOf(5) : p.threshold();
            var unit = p.thresholdUnit()==null ? p.stockUnit() : p.thresholdUnit();
            String expired = rows.stream().anyMatch(b -> b.expiryDate()!=null && b.expiryDate().isBefore(today)
                && b.quantity()!=null && b.quantity().signum()>0) ? "已过期库存不计入可用量，请按当地指引交正规回收点。" : "";
            if (!p.active() || f.usable()!=null) {
                boolean low = p.active() && f.usable().compareTo(limit)<=0;
                syncIssue(p, users, "LOW_STOCK", low ? new PlanInventoryService.Issue("LOW_STOCK",
                    "低库存："+p.name(), "剩余 "+num(f.usable())+" "+unit+"，阈值 "+num(limit)+" "+unit+"。"+CHECK+expired,
                    null,f.usable(),unit) : null);
            }
            if (!p.active() || f.known() && !p.paused()) {
                boolean gap = p.active() && f.gap().signum()>0;
                String reason = f.expiryLimited() ? "总量看似够，但部分库存到计划使用时已过期" : "库存量不足";
                syncIssue(p, users, "STOCK_GAP", gap ? new PlanInventoryService.Issue("STOCK_GAP",
                    (f.expiryLimited()?"有效库存不足：":"库存量不足：")+p.name(),
                    reason+"。预计首次不足日期 "+f.first()+"，计划累计缺口 "+num(f.gap())+" "+p.doseUnit()+"。"+CHECK+expired,
                    f.first(),f.gap(),p.doseUnit()) : null);
            }
        });
    }

    private static String num(BigDecimal n) { return n.stripTrailingZeros().toPlainString(); }

    // 预警周期与消息已读状态分开。持有计划行锁，同一缺口变化仅更新原消息。
    private void syncIssue(PlanInventoryService.Plan p, Set<String> users, String kind, PlanInventoryService.Issue next) {
        var active = jdbc.queryForList("SELECT episode FROM plan_stock_issues WHERE plan_id=? AND kind=? FOR UPDATE",
            String.class,p.id(),kind);
        if (next==null && active.isEmpty()) return;
        String episode = active.isEmpty()?UUID.randomUUID().toString():active.get(0);
        String link = "/pages/plan-list/plan-list?profileId="+p.profile()+"&planId="+p.id()+"&issue="+episode;
        if (next==null) {
            jdbc.update("DELETE FROM plan_stock_issues WHERE plan_id=? AND kind=?",p.id(),kind);
            jdbc.update("UPDATE user_notifications SET title=LEFT(CONCAT('已解除 · ',title),120) WHERE category='SYSTEM' AND link=?",link);
            return;
        }
        String title = next.title().substring(0, Math.min(120,next.title().length()));
        if (active.isEmpty()) {
            jdbc.update("""
                INSERT INTO plan_stock_issues(plan_id,kind,episode,title,body,first_short_date,amount,unit)
                VALUES (?,?,?,?,?,?,?,?)
                """,p.id(),kind,episode,title,next.body(),next.firstShortDate(),next.amount(),next.unit());
        } else {
            jdbc.update("""
                UPDATE plan_stock_issues SET title=?,body=?,first_short_date=?,amount=?,unit=?
                WHERE plan_id=? AND kind=? AND (title<>? OR body<>?)
                """,title,next.body(),next.firstShortDate(),next.amount(),next.unit(),p.id(),kind,title,next.body());
        }
        for (String user : users) {
            alert(p.profile(),user,kind,p.id()+"|"+episode,title,next.body(),link, LocalDateTime.now());
            if (!active.isEmpty()) jdbc.update("""
                UPDATE user_notifications SET title=?,body=? WHERE user_id=? AND category='SYSTEM' AND link=?
                AND (title<>? OR body<>?)
                """,title,next.body(),user,link,title,next.body());
        }
    }

    private Set<String> recipients(String profile) {
        Set<String> users = new LinkedHashSet<>(jdbc.queryForList(
            "SELECT u.id FROM medication_profiles pr JOIN users u ON u.id=" + ReminderPreferenceService.EXECUTOR +
            " WHERE pr.id=? AND pr.status='ACTIVE' AND u.status='ACTIVE' AND u.closed_at IS NULL",
            String.class,profile));
        users.addAll(jdbc.queryForList("""
            SELECT DISTINCT u.id FROM family_relations fr
            JOIN care_authorizations ca ON ca.family_relation_id=fr.id AND ca.permission_code='VIEW_REMINDERS'
              AND ca.revoked_at IS NULL AND (ca.expires_at IS NULL OR ca.expires_at>CURRENT_TIMESTAMP)
            JOIN users u ON u.id=fr.related_user_id AND u.status='ACTIVE' AND u.closed_at IS NULL
            JOIN user_reminder_channels ch ON ch.user_id=u.id AND ch.care_alerts_enabled=1
            JOIN medication_profiles pr ON pr.id=fr.profile_id AND pr.status='ACTIVE' AND pr.owner_user_id IS NOT NULL
            WHERE fr.profile_id=? AND fr.status='ACTIVE'
            """, String.class, profile));
        return users;
    }

    private void alert(String profile, String user, String type, String key, String title, String body, String link, LocalDateTime now) {
        String id = UUID.randomUUID().toString();
        String shortTitle = title.length() > 120 ? title.substring(0, 120) : title;
        if (jdbc.update("""
            INSERT IGNORE INTO reminder_alerts (id,user_id,alert_type,dedupe_key,title,body,channel,created_at)
            VALUES (?,?,?,?,?,?,'IN_APP',?)
            """, id, user, type, key, shortTitle, body.length() > 400 ? body.substring(0, 400) : body, Timestamp.valueOf(now)) == 1) {
            notifications.notify(user, "SYSTEM", shortTitle, body, link);
            dispatch.enqueue(user,profile,null,id,type);
        }
    }
}
