package com.example.medremind.service;

import com.example.medremind.domain.SystemActor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 漏服两阶段提醒、授权家属预警与有效期预警。
 *
 * 开题「用药提醒」要求：使用 Quartz 调度站内提醒并记录服药状态，
 * 研究短信和推送接入，提供漏服补提醒及授权家属预警。
 * 「用药档案」要求：对距有效期不足 30 天的药品进行预警。
 *
 * 两阶段（起点均为谱系根的原定时间，延后不重置窗口）：
 * 1. 超过预警阈值：只发提醒，不改任务状态（仍 PENDING），阈值按每个收件人自己的设置；
 * 2. 超过自动标记阈值：条件 UPDATE 把任务写成 MISSED，追加一条 MISSED 服药记录并通知，
 *    阈值按档案有效负责人；标记后仍可在详情页补记 TAKEN，原 MISSED 记录保留。
 *
 * 同一件事只提醒一次：reminder_alerts 的唯一键 (user_id, alert_type, dedupe_key)
 * 配合 INSERT IGNORE，保证 Quartz 重复触发或重启后不会刷屏；预警与已落库用不同 alert_type，
 * 互不吞掉。历史 MISSED_DOSE 告警也保持原样，不与新类型冲突。
 */
@Service
public class ReminderAlertService {

    private static final Logger log = LoggerFactory.getLogger(ReminderAlertService.class);

    private static final String ALERT_WARNING = "MISSED_DOSE_WARNING";
    private static final String ALERT_RECORDED = "MISSED_DOSE_RECORDED";
    private static final String ALERT_EXPIRY = "EXPIRY";
    private static final String CHANNEL_IN_APP = "IN_APP";

    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final SmsGateway sms;
    private final CryptoService crypto;
    private final ReminderPreferenceService prefs;
    private final TransactionTemplate tx;
    private final boolean autoEnabled;
    private final int lookbackHours;
    private final int defaultWarningMinutes;
    private final int defaultAutoMinutes;
    private final int expiryDays;

    public ReminderAlertService(JdbcTemplate jdbc, NotificationService notifications,
                                SmsGateway sms, CryptoService crypto,
                                PlatformTransactionManager manager,
                                ReminderPreferenceService prefs,
                                @Value("${app.reminder.auto-missed-enabled:true}") boolean autoEnabled,
                                @Value("${app.reminder.auto-missed-lookback-hours:25}") int lookbackHours,
                                @Value("${app.reminder.missed-warning-minutes:30}") int warningMinutes,
                                @Value("${app.reminder.missed-window-minutes:60}") int autoMinutes,
                                @Value("${app.reminder.expiry-alert-days:30}") int expiryDays) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.sms = sms;
        this.crypto = crypto;
        this.prefs = prefs;
        this.tx = new TransactionTemplate(manager);
        this.autoEnabled = autoEnabled;
        this.lookbackHours = Math.max(1, lookbackHours);
        this.defaultWarningMinutes = warningMinutes;
        this.defaultAutoMinutes = autoMinutes;
        this.expiryDays = Math.max(1, Math.min(expiryDays, 90));
    }

    /* ---------------------------- 漏服两阶段扫描 ---------------------------- */

    /** Quartz 入口：每次取当前服务器时间；测试可直接调带参重载注入固定时间 */
    public void scanMissedDoses() {
        scanMissedDoses(LocalDateTime.now());
    }

    /**
     * 扫描最近 lookbackHours 内到点、仍未确认的剂次。
     *
     * 判定必须用谱系根的 scheduled_at：延后的载体时间更晚，按载体判会把窗口一起后移，
     * MAX_POSTPONE_TIMES=2 就形同虚设。计划只取启用且未删除的，暂停与疗程结束不跳过。
     */
    public void scanMissedDoses(LocalDateTime now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT t.id AS task_id, t.scheduled_at AS carrier_at, p.profile_id,
                   m.display_name AS medicine_name, pr.display_name AS profile_name,
                   COALESCE(r2.scheduled_at, r1.scheduled_at, t.scheduled_at) AS root_at
              FROM reminder_tasks t
              LEFT JOIN reminder_tasks r1 ON r1.id = t.source_task_id
              LEFT JOIN reminder_tasks r2 ON r2.id = r1.source_task_id
              JOIN medication_plans p ON p.id = t.plan_id
                   AND p.status = 'ACTIVE' AND p.deleted_at IS NULL AND p.reminder_enabled = 1
              JOIN medication_profiles pr ON pr.id = p.profile_id AND pr.status = 'ACTIVE'
              JOIN medicines m ON m.id = p.medicine_id
             WHERE t.status = 'PENDING'
               AND t.scheduled_at >= ?
               AND t.scheduled_at <= ?
             ORDER BY root_at
             LIMIT 100
            """, Timestamp.valueOf(now.minusHours(lookbackHours)), Timestamp.valueOf(now));

        for (Map<String, Object> row : rows) {
            String taskId = str(row.get("task_id"));
            String profileId = str(row.get("profile_id"));
            String medicineName = str(row.get("medicine_name"));
            String profileName = str(row.get("profile_name"));
            String when = str(row.get("root_at"));
            LocalDateTime rootAt = asDateTime(row.get("root_at"));
            if (rootAt == null) continue;
            try {
                int auto = autoMinutes(profileId);
                // 含今天：今天到点后超过阈值同样标记；autoEnabled=false 时只做预警
                if (autoEnabled && !rootAt.plusMinutes(auto).isAfter(now)) {
                    recordMissed(taskId, profileId, medicineName, profileName, when, auto, now);
                    continue;
                }
                for (String userId : recipients(profileId)) {
                    int warning = warningMinutes(userId);
                    if (rootAt.plusMinutes(warning).isAfter(now)) continue;
                    String title = "漏服预警：" + medicineName;
                    String body = "「" + profileName + "」的 " + medicineName + " 原定 " + when
                        + " 服药，已超过 " + warning + " 分钟未确认。请尽快确认或补记；超过 "
                        + auto + " 分钟将自动记为漏服。";
                    tx.executeWithoutResult(status -> {
                        if (claimAlert(jdbc, userId, ALERT_WARNING, taskId, title, body)) {
                            notifications.notify(userId, "SYSTEM", title, body, "/reminders/" + taskId);
                            sendSms(jdbc, userId, taskId, medicineName, ALERT_WARNING,
                                "有一剂用药尚未确认，请及时核对。");
                        }
                    });
                }
            } catch (Exception e) {
                log.warn("漏服两阶段扫描失败，任务={}，错误类型={}", taskId, e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 自动标记漏服：条件 UPDATE 是跨实例的幂等闸门，返回 1 才追加事实记录与通知。
     * 不扣库存——只有补记 TAKEN 才算一次实际服药。
     */
    private void recordMissed(String taskId, String profileId, String medicineName, String profileName,
                              String when, int auto, LocalDateTime now) {
        List<String> recipients = recipients(profileId);
        String title = "已记录漏服：" + medicineName;
        String body = "「" + profileName + "」的 " + medicineName + " 原定 " + when
            + " 服药，超过 " + auto + " 分钟未确认，系统已记为漏服。如已服药，请进入提醒详情补记；"
            + "补记不会删除原漏服记录。";
        tx.executeWithoutResult(status -> {
            int updated = jdbc.update(
                "UPDATE reminder_tasks SET status='MISSED', postponed_until=NULL WHERE id=? AND status='PENDING'",
                taskId);
            if (updated == 0) return;   // 已被确认/取消/另一实例标记
            jdbc.update("INSERT INTO medication_records "
                    + "(id, reminder_task_id, action, medicine_name, actor_id, actor_role, actual_at, note) "
                    + "VALUES (?,?,'MISSED',?,?,'SYSTEM',?,?)",
                UUID.randomUUID().toString(), taskId, medicineName, SystemActor.USER_ID,
                Timestamp.valueOf(now), "超过自动标记阈值 " + auto + " 分钟未确认，由系统自动记录漏服");
            for (String userId : recipients) {
                if (claimAlert(jdbc, userId, ALERT_RECORDED, taskId, title, body)) {
                    notifications.notify(userId, "SYSTEM", title, body, "/reminders/" + taskId);
                    sendSms(jdbc, userId, taskId, medicineName, ALERT_RECORDED,
                        "系统已记录漏服；如已服药请进入提醒详情补记，补记不会删除原漏服记录。");
                }
            }
        });
    }

    /* ---------------------------- 有效期预警 ---------------------------- */

    /**
     * 距有效期不足 N 天且仍有存量的在服药品。
     * 同一计划 + 同一到期日只提醒一次，避免每 6 小时调度重复推送。
     */
    public void scanExpiring() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT p.id AS plan_id, p.profile_id, p.expiry_date,
                   COALESCE(p.remaining_quantity, p.total_quantity) AS remaining,
                   p.quantity_unit, m.display_name AS medicine_name,
                   pr.display_name AS profile_name
              FROM medication_plans p
              JOIN medication_profiles pr ON pr.id = p.profile_id AND pr.status = 'ACTIVE'
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.status = 'ACTIVE' AND p.deleted_at IS NULL
               AND p.expiry_date IS NOT NULL
               AND p.expiry_date >= CURDATE()
               AND p.expiry_date <= DATE_ADD(CURDATE(), INTERVAL ? DAY)
               AND COALESCE(p.remaining_quantity, p.total_quantity, 1) > 0
             ORDER BY p.expiry_date
             LIMIT 100
            """, expiryDays);

        for (Map<String, Object> row : rows) {
            String planId = str(row.get("plan_id"));
            String profileId = str(row.get("profile_id"));
            String expiry = str(row.get("expiry_date"));
            String medicineName = str(row.get("medicine_name"));
            String profileName = str(row.get("profile_name"));
            String remaining = row.get("remaining") == null ? "" : row.get("remaining").toString();
            String unit = str(row.get("quantity_unit"));
            try {
                String title = "药品即将到期：" + medicineName;
                String body = "「" + profileName + "」的 " + medicineName + " 有效期至 " + expiry
                    + "，距到期不足 " + expiryDays + " 天，剩余 " + remaining + unit
                    + "。请及时核对药盒并按需更换，过期药品请勿继续服用。";
                for (String userId : recipients(profileId)) {
                    boolean fresh = claimAlert(userId, ALERT_EXPIRY, planId + "|" + expiry, title, body);
                    if (fresh) {
                        notifications.notify(userId, "SYSTEM", title, body, "/reminders/plans");
                    }
                }
            } catch (Exception e) {
                log.warn("有效期预警写入失败，计划={}，错误类型={}", planId, e.getClass().getSimpleName());
            }
        }
    }

    /* ---------------------------- 短信（可选渠道） ---------------------------- */

    /**
     * 给指定用户发一条漏服短信。手机号在库里是 AES 密文（见 CryptoService），
     * 未绑定、未验证、未开启短信或网关未配置时静默跳过——
     * 站内消息是主渠道，短信只是增强，不能因为短信失败影响预警主流程。
     *
     * alertType 决定用预警还是已落库的去重键；传入的 jdbc 可以是调用方事务里的那个。
     */
    private void sendSms(JdbcTemplate j, String userId, String taskId, String medicineName,
                         String alertType, String message) {
        if (!sms.configured()) return;
        List<Map<String, Object>> rows = j.queryForList("""
            SELECT phone, phone_verified, sms_enabled
              FROM user_reminder_channels WHERE user_id = ?
            """, userId);
        if (rows.isEmpty()) return;
        Map<String, Object> row = rows.get(0);
        if (!Boolean.TRUE.equals(row.get("phone_verified")) || !Boolean.TRUE.equals(row.get("sms_enabled"))) return;
        String phone = crypto.decrypt(str(row.get("phone")));
        if (phone == null || phone.isBlank() || !phone.matches("\\+?[0-9]{8,15}")) return;

        if (!claimAlert(j, userId, alertType, taskId + "|SMS", "漏服补提醒短信", medicineName)) return;
        try {
            sms.send(phone, "MISSED_DOSE_ALERT",
                Map.of("medicineName", medicineName, "message", message),
                UUID.randomUUID().toString());
        } catch (Exception e) {
            log.warn("漏服短信发送失败，用户={}，错误类型={}", userId, e.getClass().getSimpleName());
        }
    }

    /* ------------------------------ 内部方法 ------------------------------ */

    /** 收件人 = 档案本人 + 主要联系人 + 仍持有提醒查看权限的授权家属（口径与原有实现一致） */
    private List<String> recipients(String profileId) {
        return jdbc.queryForList("""
            SELECT DISTINCT u.id AS user_id
              FROM users u
             WHERE u.status = 'ACTIVE' AND u.closed_at IS NULL
               AND (u.id = (SELECT owner_user_id FROM medication_profiles WHERE id = ?)
                    OR u.id = (SELECT primary_contact_user_id FROM medication_profiles WHERE id = ?)
                    OR EXISTS (
                        SELECT 1 FROM family_relations fr
                        JOIN care_authorizations ca ON ca.family_relation_id = fr.id
                             AND ca.permission_code IN ('VIEW_REMINDERS', 'VIEW_MEDICATION_RECORDS')
                             AND ca.revoked_at IS NULL
                             AND (ca.expires_at IS NULL OR ca.expires_at > NOW())
                       WHERE fr.profile_id = ? AND fr.related_user_id = u.id AND fr.status = 'ACTIVE'))
            """, String.class, profileId, profileId, profileId);
    }

    /** 独立入口自己开事务；已处在事务中的调用方用下面的重载，避免在事务里再开事务 */
    private boolean claimAlert(String userId, String type, String dedupe, String title, String body) {
        return Boolean.TRUE.equals(tx.execute(status -> claimAlert(jdbc, userId, type, dedupe, title, body)));
    }

    /** 用唯一键抢占这条提醒：返回 true 表示本轮是第一次，调用方才发消息 */
    private boolean claimAlert(JdbcTemplate j, String userId, String type, String dedupe, String title, String body) {
        return j.update("""
            INSERT IGNORE INTO reminder_alerts
                (id, user_id, alert_type, dedupe_key, title, body, channel)
            VALUES (?,?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), userId, type, dedupe,
            truncate(title, 120), truncate(body, 400), CHANNEL_IN_APP) == 1;
    }

    /** 偏好读取失败不阻断整轮扫描，回落到服务端默认（配置里的兜底值） */
    private int autoMinutes(String profileId) {
        try {
            return prefs.autoMinutesForProfile(profileId);
        } catch (Exception e) {
            log.warn("读取自动标记阈值失败，档案={}，使用默认值 {}", profileId, defaultAutoMinutes);
            return defaultAutoMinutes;
        }
    }

    private int warningMinutes(String userId) {
        try {
            return prefs.warningMinutesForUser(userId);
        } catch (Exception e) {
            log.warn("读取预警阈值失败，用户={}，使用默认值 {}", userId, defaultWarningMinutes);
            return defaultWarningMinutes;
        }
    }

    private static LocalDateTime asDateTime(Object value) {
        if (value == null) return null;
        if (value instanceof Timestamp) return ((Timestamp) value).toLocalDateTime();
        try {
            return LocalDateTime.parse(value.toString().replace(' ', 'T'));
        } catch (Exception invalid) {
            return null;
        }
    }

    private static String str(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
