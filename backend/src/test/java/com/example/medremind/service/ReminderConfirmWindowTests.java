package com.example.medremind.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「确认服药」时间窗口：本日、且时间点不晚于 now + 120 分钟才允许确认。
 *
 * 测的是包级静态纯函数 confirmAllowed（现在作为参数注入），不依赖数据库与时钟。
 * 覆盖：本日已过时间点补记、边界等号、越界、跨日、非法时间、延后载体按自身时间判定。
 */
class ReminderConfirmWindowTests {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 20, 8, 0);
    private static final int AHEAD = 120;

    @Test
    void todayPastDoseCanStillBeMadeUp() {
        assertTrue(ReminderService.confirmAllowed("2026-10-20T06:16", NOW, AHEAD));
    }

    @Test
    void exactlyTwoHoursAheadIsAllowed() {
        assertTrue(ReminderService.confirmAllowed("2026-10-20T10:00", NOW, AHEAD));
    }

    @Test
    void twoHoursAndOneMinuteAheadIsRejected() {
        assertFalse(ReminderService.confirmAllowed("2026-10-20T10:01", NOW, AHEAD));
    }

    @Test
    void tomorrowIsRejected() {
        assertFalse(ReminderService.confirmAllowed("2026-10-21T06:16", NOW, AHEAD));
    }

    @Test
    void yesterdayIsRejected() {
        assertFalse(ReminderService.confirmAllowed("2026-10-19T20:00", NOW, AHEAD));
    }

    @Test
    void acrossMidnightIsRejected() {
        LocalDateTime lateNight = LocalDateTime.of(2026, 10, 20, 23, 30);
        assertFalse(ReminderService.confirmAllowed("2026-10-21T00:30", lateNight, AHEAD));
    }

    @Test
    void invalidOrBlankTimeIsRejected() {
        assertFalse(ReminderService.confirmAllowed("not-a-time", NOW, AHEAD));
        assertFalse(ReminderService.confirmAllowed("", NOW, AHEAD));
        assertFalse(ReminderService.confirmAllowed(null, NOW, AHEAD));
        assertFalse(ReminderService.confirmAllowed("2026-10-20T08:00", null, AHEAD));
    }

    @Test
    void postponedCarrierUsesItsOwnScheduledTime() {
        // 判的是卡片展示的载体时间，不是延后谱系 root 的原定时间
        assertFalse(ReminderService.confirmAllowed("2026-10-20T10:30", NOW, AHEAD));
        assertTrue(ReminderService.confirmAllowed("2026-10-20T08:30", NOW, AHEAD));
    }
}
