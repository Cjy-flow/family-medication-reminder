package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

// 同一剂次按执行人的时间规则计算。各收件人独立选择是否接收。
@Service
public class ReminderPreferenceService {

    public static final int MIN_MINUTES = 5;
    public static final int MAX_MINUTES = 1440;

    private final JdbcTemplate jdbc;
    private final int defaultWarningMinutes;
    public static final int AFTER_WARNING = 30;
    public static final int MAX_SNOOZE = 2;
    // 未交接的照护档案才由主要联系人执行，不回退到任意联系人或创建者。
    static final String EXECUTOR = "COALESCE(pr.owner_user_id, CASE WHEN pr.profile_type='DEPENDENT' THEN pr.primary_contact_user_id END)";

    public ReminderPreferenceService(JdbcTemplate jdbc,
                                     @Value("${app.reminder.missed-warning-minutes:90}") int defaultWarningMinutes) {
        this.jdbc = jdbc;
        this.defaultWarningMinutes = clampWarning(defaultWarningMinutes);
    }

    /** 当前用户自己的两项设置，供设置页回显 */
    public Map<String, Object> current(User user) {
        ensure(user.getId());
        int warning = warningMinutesForUser(user.getId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("warningMinutes", warning);
        result.put("autoMissedMinutes", warning + AFTER_WARNING);
        Readiness settings = alertsFor(user.getId());
        result.put("doseWarningEnabled", settings.doseWarning());
        result.put("careAlertsEnabled", settings.careAlerts());
        result.put("snoozeEnabled", settings.snooze());
        result.put("snoozeMinutes", settings.interval());
        result.put("snoozeCount", settings.count());
        result.put("minMinutes", MIN_MINUTES);
        result.put("maxMinutes", MAX_MINUTES - AFTER_WARNING);
        return result;
    }

    public record Readiness(boolean doseWarning, boolean careAlerts, boolean snooze, int interval, int count) { }

    public Readiness alertsFor(String userId) {
        return jdbc.query("""
            SELECT dose_warning_enabled, care_alerts_enabled, snooze_enabled, snooze_minutes, snooze_count
              FROM user_reminder_channels WHERE user_id=?
            """, (rs, index) -> new Readiness(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3),
                Math.max(1, rs.getInt(4)), Math.min(MAX_SNOOZE, Math.max(1, rs.getInt(5)))), userId).stream().findFirst()
            .orElseGet(() -> new Readiness(true, false, false, 10, 1));
    }

    @org.springframework.transaction.annotation.Transactional
    public void updateRules(User user, Integer warning, Integer auto, Boolean doseWarning, Boolean careAlerts,
                            Boolean snooze, Integer interval, Integer count) {
        if (warning == null || auto == null || warning < MIN_MINUTES || warning > MAX_MINUTES - AFTER_WARNING || auto != warning + AFTER_WARNING) {
            throw new BusinessException("INVALID_REMINDER_PREFERENCES",
                "漏服预警应为 5 至 1410 分钟，自动标记时间应为预警时间加 30 分钟", HttpStatus.BAD_REQUEST);
        }
        ensure(user.getId());
        Readiness previous = alertsFor(user.getId());
        boolean on = snooze == null ? previous.snooze() : snooze;
        int minutes = interval == null ? previous.interval() : interval;
        int times = count == null ? previous.count() : count;
        if (minutes < 1 || times < 1 || minutes > MAX_MINUTES || times > MAX_SNOOZE
            || on && minutes * times > warning) {
            throw new BusinessException("INVALID_REMINDER_PREFERENCES",
                "稍后提醒只能设置 1 或 2 次，间隔须为正整数，最后一次不得晚于漏服预警", HttpStatus.BAD_REQUEST);
        }
        jdbc.update("""
            UPDATE user_reminder_channels SET missed_warning_minutes=?, auto_missed_minutes=?,
                dose_warning_enabled=?, care_alerts_enabled=?, snooze_enabled=?, snooze_minutes=?, snooze_count=?
             WHERE user_id=?
            """, warning, auto, doseWarning == null ? previous.doseWarning() : doseWarning,
                careAlerts == null ? previous.careAlerts() : careAlerts, on, minutes, times, user.getId());
    }

    /** 确保配置行存在；新增列都带默认值，INSERT IGNORE 不影响已有渠道配置 */
    public void ensure(String userId) {
        jdbc.update("INSERT IGNORE INTO user_reminder_channels (user_id,missed_warning_minutes,auto_missed_minutes) VALUES (?,?,?)",
            userId,defaultWarningMinutes,defaultWarningMinutes + AFTER_WARNING);
    }

    public String executor(String profileId) {
        return jdbc.queryForList("SELECT " + EXECUTOR + " FROM medication_profiles pr WHERE pr.id=? AND pr.status='ACTIVE'",
            String.class,profileId).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    // 同一稍后提醒发给多人只占一次。手动延后和自动稍后提醒共用 2 次额度。
    public int sentSnoozes(String rootId) {
        return jdbc.queryForObject("""
            SELECT COUNT(DISTINCT dedupe_key) FROM reminder_alerts
             WHERE alert_type='SNOOZE' AND dedupe_key LIKE ?
            """,Integer.class,rootId+"|%");
    }

    public int warningMinutesForProfile(String profileId) {
        return warningMinutesForUser(executor(profileId));
    }

    public int autoMinutesForProfile(String profileId) {
        return warningMinutesForProfile(profileId) + AFTER_WARNING;
    }

    /** 某个收件人自己的预警阈值；没有配置行时用服务端默认 */
    public int warningMinutesForUser(String userId) {
        if (userId == null || userId.isBlank()) return defaultWarningMinutes;
        Integer value = query("SELECT missed_warning_minutes FROM user_reminder_channels WHERE user_id = ?",
            userId, defaultWarningMinutes);
        return effectiveWarning(value);
    }

    private Integer query(String sql, String userId, int fallback) {
        try {
            Integer value = jdbc.queryForObject(sql, Integer.class, userId);
            return value == null ? fallback : value;
        } catch (EmptyResultDataAccessException missing) {
            return fallback;
        }
    }

    int effectiveWarning(Object stored) {
        return stored instanceof Number n ? clampWarning(n.intValue()) : defaultWarningMinutes;
    }

    private int clampWarning(int value) {
        return Math.max(MIN_MINUTES, Math.min(MAX_MINUTES - AFTER_WARNING, value));
    }
}
