package com.example.medremind.service;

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
 * 漏服补提醒、授权家属预警与有效期预警。
 *
 * 开题「用药提醒」要求：使用 Quartz 调度站内提醒并记录服药状态，
 * 研究短信和推送接入，提供漏服补提醒及授权家属预警。
 * 「用药档案」要求：对距有效期不足 30 天的药品进行预警。
 *
 * 两条边界：
 * 1. 只提示、不代用户改状态。逾期未确认的剂次仍是 PENDING，
 *    真正的漏服统计由 StatisticsService 按窗口判定，两处口径一致；
 * 2. 同一件事只提醒一次。reminder_alerts 的唯一键 (user_id, alert_type, dedupe_key)
 *    配合 INSERT IGNORE，保证 Quartz 重复触发或重启后不会刷屏。
 */
@Service
public class ReminderAlertService {

    private static final Logger log = LoggerFactory.getLogger(ReminderAlertService.class);

    private static final String ALERT_MISSED = "MISSED_DOSE";
    private static final String ALERT_EXPIRY = "EXPIRY";
    private static final String CHANNEL_IN_APP = "IN_APP";

    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final SmsGateway sms;
    private final CryptoService crypto;
    private final TransactionTemplate tx;
    private final int missedWindowMinutes;
    private final int expiryDays;

    public ReminderAlertService(JdbcTemplate jdbc, NotificationService notifications,
                                SmsGateway sms, CryptoService crypto,
                                PlatformTransactionManager manager,
                                @Value("${app.reminder.missed-window-minutes:60}") int missedWindowMinutes,
                                @Value("${app.reminder.expiry-alert-days:30}") int expiryDays) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.sms = sms;
        this.crypto = crypto;
        this.tx = new TransactionTemplate(manager);
        this.missedWindowMinutes = Math.max(5, Math.min(missedWindowMinutes, 1440));
        this.expiryDays = Math.max(1, Math.min(expiryDays, 90));
    }

    /* ---------------------------- 漏服补提醒 ---------------------------- */

    /**
     * 扫描超过宽限期仍未确认的剂次，给本人与授权家属各写一条站内消息。
     *
     * 只取最近 24 小时的 PENDING 任务：更早的历史数据要么早已处理，
     * 要么属于停用计划，全表扫描既没意义也会让每轮调度越来越慢。
     */
    public void scanMissedDoses() {
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT t.id AS task_id, t.plan_id, t.scheduled_at, p.profile_id,
                   m.display_name AS medicine_name, pr.display_name AS profile_name
              FROM reminder_tasks t
              JOIN medication_plans p ON p.id = t.plan_id
                   AND p.status = 'ACTIVE' AND p.deleted_at IS NULL
              JOIN medication_profiles pr ON pr.id = p.profile_id AND pr.status = 'ACTIVE'
              JOIN medicines m ON m.id = p.medicine_id
             WHERE t.status = 'PENDING'
               AND t.scheduled_at <= ?
               AND t.scheduled_at >= ?
             ORDER BY t.scheduled_at
             LIMIT 100
            """, Timestamp.valueOf(now.minusMinutes(missedWindowMinutes)),
            Timestamp.valueOf(now.minusHours(24)));

        for (Map<String, Object> row : rows) {
            String taskId = str(row.get("task_id"));
            String profileId = str(row.get("profile_id"));
            String medicineName = str(row.get("medicine_name"));
            String profileName = str(row.get("profile_name"));
            String when = str(row.get("scheduled_at"));
            try {
                String title = "漏服补提醒：" + medicineName;
                String body = "「" + profileName + "」的 " + medicineName + " 原定 " + when
                    + " 服药，超过 " + missedWindowMinutes + " 分钟仍未确认。请核对后补记，不要重复服药。";
                for (String userId : recipients(profileId)) {
                    String dedupe = taskId;
                    boolean fresh = claimAlert(userId, ALERT_MISSED, dedupe, title, body);
                    if (fresh) {
                        notifications.notify(userId, "SYSTEM", title, body, "/reminders/" + taskId);
                        // 外部渠道是增强：内部已按"是否绑定、验证、开启、网关是否配置"逐项跳过
                        sendMissedDoseSms(userId, taskId, medicineName);
                    }
                }
            } catch (Exception e) {
                log.warn("漏服预警写入失败，任务={}，错误类型={}", taskId, e.getClass().getSimpleName());
            }
        }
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
     * 给指定用户发一条漏服补提醒短信。
     *
     * 手机号在库里是 AES 密文（见 CryptoService），发送前必须解密；
     * 未绑定、未验证、未开启短信，或网关未配置时静默跳过——
     * 站内消息是主渠道，外部渠道只是增强，不能因为短信失败影响预警主流程。
     */
    public void sendMissedDoseSms(String userId, String taskId, String medicineName) {
        if (!sms.configured()) return;
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT phone, phone_verified, sms_enabled
              FROM user_reminder_channels WHERE user_id = ?
            """, userId);
        if (rows.isEmpty()) return;
        Map<String, Object> row = rows.get(0);
        if (!Boolean.TRUE.equals(row.get("phone_verified")) || !Boolean.TRUE.equals(row.get("sms_enabled"))) return;
        String phone = crypto.decrypt(str(row.get("phone")));
        if (phone == null || phone.isBlank() || !phone.matches("\\+?[0-9]{8,15}")) return;

        String dedupe = taskId + "|SMS";
        if (!claimAlert(userId, ALERT_MISSED, dedupe, "漏服补提醒短信", medicineName)) return;
        try {
            sms.send(phone, "MISSED_DOSE_ALERT",
                Map.of("medicineName", medicineName, "message", "有一剂用药尚未确认，请及时核对。"),
                UUID.randomUUID().toString());
        } catch (Exception e) {
            log.warn("漏服短信发送失败，用户={}，错误类型={}", userId, e.getClass().getSimpleName());
        }
    }

    /* ------------------------------ 内部方法 ------------------------------ */

    /**
     * 收件人 = 档案本人 + 主要联系人 + 仍持有提醒查看权限的授权家属。
     * 权限口径与 MedicationProfileService 一致：关系 ACTIVE、授权未撤销且未过期。
     */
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

    /**
     * 用唯一键抢占这条提醒：返回 true 表示本轮是第一次，调用方才发站内消息。
     * 写告警记录与写站内消息放在同一事务，避免"记录了但没发出"或反之。
     */
    private boolean claimAlert(String userId, String type, String dedupe, String title, String body) {
        Boolean created = tx.execute(status -> jdbc.update("""
            INSERT IGNORE INTO reminder_alerts
                (id, user_id, alert_type, dedupe_key, title, body, channel)
            VALUES (?,?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), userId, type, dedupe,
            truncate(title, 120), truncate(body, 400), CHANNEL_IN_APP) == 1);
        return Boolean.TRUE.equals(created);
    }

    private static String str(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
