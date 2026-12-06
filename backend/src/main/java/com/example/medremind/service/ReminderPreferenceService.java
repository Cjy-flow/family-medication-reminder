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

/**
 * 漏服判定的用户级阈值。
 *
 * 两个阈值共用 user_reminder_channels 的 1:1 配置行：
 * - missed_warning_minutes：预警按**每个收件人自己**的设置发送；
 * - auto_missed_minutes：状态落库只按**档案有效负责人**（owner → 主要联系人 → 创建者）的设置执行，
 *   扫描任务、延后窗口、日历与统计都从这里取同一个值。
 */
@Service
public class ReminderPreferenceService {

    public static final int MIN_MINUTES = 5;
    public static final int MAX_MINUTES = 1440;

    private final JdbcTemplate jdbc;
    private final int defaultWarningMinutes;
    private final int defaultAutoMinutes;

    public ReminderPreferenceService(JdbcTemplate jdbc,
                                     @Value("${app.reminder.missed-warning-minutes:30}") int defaultWarningMinutes,
                                     @Value("${app.reminder.missed-window-minutes:60}") int defaultAutoMinutes) {
        this.jdbc = jdbc;
        this.defaultWarningMinutes = clampWarning(defaultWarningMinutes);
        this.defaultAutoMinutes = clampAuto(defaultAutoMinutes);
    }

    /** 当前用户自己的两项设置，供设置页回显 */
    public Map<String, Object> current(User user) {
        ensure(user.getId());
        Integer warning = query("SELECT missed_warning_minutes FROM user_reminder_channels WHERE user_id = ?",
            user.getId(), defaultWarningMinutes);
        Integer auto = query("SELECT auto_missed_minutes FROM user_reminder_channels WHERE user_id = ?",
            user.getId(), defaultAutoMinutes);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("warningMinutes", clampWarning(warning));
        result.put("autoMissedMinutes", clampAuto(auto));
        result.put("minMinutes", MIN_MINUTES);
        result.put("maxMinutes", MAX_MINUTES);
        return result;
    }

    /** 更新当前用户的阈值：范围 5~1440，且自动标记必须晚于预警 */
    public void update(User user, int warningMinutes, int autoMissedMinutes) {
        if (warningMinutes < MIN_MINUTES || warningMinutes > MAX_MINUTES
            || autoMissedMinutes < MIN_MINUTES || autoMissedMinutes > MAX_MINUTES
            || autoMissedMinutes <= warningMinutes) {
            throw new BusinessException("INVALID_REMINDER_PREFERENCES",
                "自动标记漏服时间必须晚于预警时间", HttpStatus.BAD_REQUEST);
        }
        ensure(user.getId());
        jdbc.update("UPDATE user_reminder_channels SET missed_warning_minutes = ?, auto_missed_minutes = ? WHERE user_id = ?",
            warningMinutes, autoMissedMinutes, user.getId());
    }

    /** 确保配置行存在；新增列都带默认值，INSERT IGNORE 不影响已有渠道配置 */
    public void ensure(String userId) {
        jdbc.update("INSERT IGNORE INTO user_reminder_channels (user_id) VALUES (?)", userId);
    }

    /**
     * 档案有效负责人的自动标记阈值：owner → primary_contact → created_by → 配置默认。
     */
    public int autoMinutesForProfile(String profileId) {
        if (profileId == null || profileId.isBlank()) return defaultAutoMinutes;
        Integer value;
        try {
            value = jdbc.queryForObject("""
                SELECT COALESCE(owner_ch.auto_missed_minutes,
                                primary_ch.auto_missed_minutes,
                                creator_ch.auto_missed_minutes, ?)
                  FROM medication_profiles pr
                  LEFT JOIN user_reminder_channels owner_ch ON owner_ch.user_id = pr.owner_user_id
                  LEFT JOIN user_reminder_channels primary_ch ON primary_ch.user_id = pr.primary_contact_user_id
                  LEFT JOIN user_reminder_channels creator_ch ON creator_ch.user_id = pr.created_by
                 WHERE pr.id = ?
                """, Integer.class, defaultAutoMinutes, profileId);
        } catch (EmptyResultDataAccessException missing) {
            return defaultAutoMinutes;
        }
        return clampAuto(value == null ? defaultAutoMinutes : value);
    }

    /** 某个收件人自己的预警阈值；没有配置行时用服务端默认 */
    public int warningMinutesForUser(String userId) {
        if (userId == null || userId.isBlank()) return defaultWarningMinutes;
        Integer value = query("SELECT missed_warning_minutes FROM user_reminder_channels WHERE user_id = ?",
            userId, defaultWarningMinutes);
        return clampWarning(value == null ? defaultWarningMinutes : value);
    }

    private Integer query(String sql, String userId, int fallback) {
        try {
            Integer value = jdbc.queryForObject(sql, Integer.class, userId);
            return value == null ? fallback : value;
        } catch (EmptyResultDataAccessException missing) {
            return fallback;
        }
    }

    private int clampWarning(int value) {
        return Math.max(MIN_MINUTES, Math.min(MAX_MINUTES, value));
    }

    private int clampAuto(int value) {
        return Math.max(MIN_MINUTES, Math.min(MAX_MINUTES, value));
    }
}
