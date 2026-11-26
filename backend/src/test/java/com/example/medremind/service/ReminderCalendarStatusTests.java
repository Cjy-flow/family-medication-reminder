package com.example.medremind.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 日历漏服判定。
 *
 * 验的是"过去日期 + 超过判定窗口 + 仍无结论 = 漏服"这一条，
 * 以及不能误伤的两条边界：今天的剂次仍可补记，窗口内的剂次还没到判定时点。
 */
class ReminderCalendarStatusTests {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 20, 12, 0);

    @Test
    void pastPendingDoseBeyondWindowIsMissed() {
        assertEquals("MISSED",
            ReminderService.calendarStatus("PENDING", "2026-10-16T18:00", NOW, 60));
    }

    @Test
    void pastPendingDoseStillInsideWindowStaysPending() {
        // 前天 23:50 + 24 小时窗口还没到，此刻不能算漏服
        assertEquals("PENDING",
            ReminderService.calendarStatus("PENDING", "2026-10-19T23:50", NOW, 1440));
    }

    @Test
    void todayOverdueDoseStaysActionable() {
        // 今天的剂次本日内仍可补记；是否落成记录由「超时自动记录漏服」决定
        assertEquals("PENDING",
            ReminderService.calendarStatus("PENDING", "2026-10-20T08:00", NOW, 60));
    }

    @Test
    void settledDosesKeepTheirStatus() {
        assertEquals("COMPLETED",
            ReminderService.calendarStatus("COMPLETED", "2026-10-16T08:00", NOW, 60));
        assertEquals("SKIPPED",
            ReminderService.calendarStatus("SKIPPED", "2026-10-16T08:00", NOW, 60));
    }

    @Test
    void postponedDoseUsesRootScheduledTime() {
        assertEquals("MISSED",
            ReminderService.calendarStatus("POSTPONED", "2026-10-16T18:00", NOW, 60));
    }

    @Test
    void invalidScheduledTimeIsLeftUntouched() {
        assertEquals("PENDING",
            ReminderService.calendarStatus("PENDING", "not-a-time", NOW, 60));
        assertEquals("PENDING",
            ReminderService.calendarStatus("PENDING", null, NOW, 60));
    }
}
