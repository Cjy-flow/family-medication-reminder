package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.repository.ProfileMedicineRepository;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.ReminderRepository.PlanInventory;
import com.example.medremind.repository.ReminderRepository.TaskRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 统计口径测试（开题「统计按时服药率、漏服次数和药品消耗，估算剩余数量及耗尽时间」）。
 *
 * 用 Mockito 固定住三类最容易算错的地方：
 * - 依从率分母只含"已服 + 漏服"，跳过与待确认不进分母；
 * - 延后产生的谱系链只算一个剂次，不能把一次服药算成多次；
 * - 没登记库存时不得把"没登记"显示成 0，也不估算耗尽天数。
 */
class StatisticsServiceTest {

    private ReminderRepository reminders;
    private MedicationProfileService profiles;
    private ProfileMedicineRepository profileMedicines;
    private StatisticsService service;
    private User user;

    @BeforeEach
    void setUp() {
        reminders = mock(ReminderRepository.class);
        profiles = mock(MedicationProfileService.class);
        profileMedicines = mock(ProfileMedicineRepository.class);
        service = new StatisticsService(reminders, profiles, profileMedicines, mock(PlanInventoryService.class));
        user = mock(User.class);
        when(profiles.hasPermission(user,"p1","VIEW_PROFILE")).thenReturn(true);
        when(profiles.resolveCurrentProfileId(user)).thenReturn("p1");
        when(profiles.list(user)).thenReturn(List.of());
        when(reminders.planInventories("p1")).thenReturn(List.of());
    }

    private static TaskRow task(String id, String planId, String date, String status, String sourceTaskId) {
        return new TaskRow(id, planId, "p1", "m1", "测试药", "1 片", "每日 1 次", "SELF_OTC",
            null, null, "本人", "2026-11-01", null, 7, 1,
            "ACTIVE", null, date + "T08:00:00", status, null, sourceTaskId, "本人档案", null);
    }

    @Test
    void adherenceRateCountsOnlyTakenAndMissed() {
        when(reminders.findTasksBetween(eq("p1"), any(), any())).thenReturn(List.of(
            task("t1", "plan1", "2026-11-20", "COMPLETED", null),
            task("t2", "plan1", "2026-11-21", "MISSED", null),
            task("t3", "plan1", "2026-11-22", "SKIPPED", null),
            task("t4", "plan1", "2026-11-23", "COMPLETED", null)
        ));
        when(reminders.findTasksOfPlans(anyList())).thenAnswer(inv ->
            List.of(task("t1", "plan1", "2026-11-20", "COMPLETED", null),
                task("t2", "plan1", "2026-11-21", "MISSED", null),
                task("t3", "plan1", "2026-11-22", "SKIPPED", null),
                task("t4", "plan1", "2026-11-23", "COMPLETED", null)));

        ReminderDtos.StatisticsResponse result = service.statistics(user, "p1",
            "2026-11-20", "2026-11-23", 60);

        assertThat(result.summary().taken()).isEqualTo(2);
        assertThat(result.summary().missed()).isEqualTo(1);
        assertThat(result.summary().skipped()).isEqualTo(1);
        // 2 ÷ (2 + 1) = 66.7%
        assertThat(result.summary().adherenceRate()).isEqualTo(66.7);
    }

    @Test
    void postponedChainCountsAsOneDose() {
        TaskRow root = task("t1", "plan1", "2026-11-20", "POSTPONED", null);
        TaskRow moved = task("t2", "plan1", "2026-11-20", "COMPLETED", "t1");
        when(reminders.findTasksBetween(eq("p1"), any(), any())).thenReturn(List.of(root, moved));
        when(reminders.findTasksOfPlans(anyList())).thenReturn(List.of(root, moved));

        ReminderDtos.StatisticsResponse result = service.statistics(user, "p1",
            "2026-11-20", "2026-11-20", 60);

        assertThat(result.summary().expected()).isEqualTo(1);
        assertThat(result.summary().taken()).isEqualTo(1);
        assertThat(result.plans()).hasSize(1);
        assertThat(result.plans().get(0).takenDoses()).isEqualTo(1);
    }

    @Test
    void unregisteredInventoryIsNotReportedAsZero() {
        when(reminders.findTasksBetween(eq("p1"), any(), any())).thenReturn(List.of());
        when(reminders.planInventories("p1")).thenReturn(List.of(
            new PlanInventory("plan1", "m1", "测试药", "1 片", null, null,
                null, null, null, null, 1, 1)));

        ReminderDtos.StatisticsResponse result = service.statistics(user, "p1",
            "2026-11-20", "2026-11-23", 60);

        ReminderDtos.PlanConsumption plan = result.plans().get(0);
        assertThat(plan.remainingQuantity()).isNull();
        assertThat(plan.daysRemaining()).isNull();
        assertThat(plan.totalQuantity()).isNull();
    }

    @Test
    void remainingDaysAreEstimatedFromDailyConsumption() {
        when(reminders.findTasksBetween(eq("p1"), any(), any())).thenReturn(List.of());
        when(reminders.planInventories("p1")).thenReturn(List.of(
            new PlanInventory("plan1", "m1", "测试药", "1 片", new BigDecimal("2"), "片",
                new BigDecimal("30"), new BigDecimal("20"), "片", null, 2, 1)));

        ReminderDtos.StatisticsResponse result = service.statistics(user, "p1",
            "2026-11-20", "2026-11-23", 60);

        ReminderDtos.PlanConsumption plan = result.plans().get(0);
        // 每次 2 片 × 每天 2 次 ÷ 每 1 天 = 4 片/天；20 ÷ 4 = 5 天
        assertThat(plan.dailyConsumption()).isEqualByComparingTo("4.00");
        assertThat(plan.daysRemaining()).isEqualTo(5);
    }

    @Test
    void expiringOnlyReportsWithinWindowAndWithStock() {
        LocalDate today = LocalDate.now();
        when(reminders.planInventories("p1")).thenReturn(List.of(
            new PlanInventory("soon", "m1", "快到期", "1 片", null, null,
                new BigDecimal("10"), new BigDecimal("5"), "片",
                today.plusDays(5).toString(), 1, 1),
            new PlanInventory("empty", "m2", "已吃完", "1 片", null, null,
                new BigDecimal("10"), BigDecimal.ZERO, "片",
                today.plusDays(3).toString(), 1, 1),
            new PlanInventory("far", "m3", "还早", "1 片", null, null,
                new BigDecimal("10"), new BigDecimal("5"), "片",
                today.plusDays(60).toString(), 1, 1)));

        when(profileMedicines.findExpiringByProfile("p1", 30)).thenReturn(List.of());

        ReminderDtos.ExpiringResponse result = service.expiring(user, "p1", 30);

        assertThat(result.withinDays()).isEqualTo(30);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).medicineName()).isEqualTo("快到期");
        assertThat(result.items().get(0).daysToExpiry()).isEqualTo(5);
    }

    @Test
    void expiringMergesProfileMedicinesWithoutLosingPlanSource() {
        LocalDate today = LocalDate.now();
        when(reminders.planInventories("p1")).thenReturn(List.of(
            new PlanInventory("plan1", "m1", "计划药品", "1 片", null, null,
                new BigDecimal("10"), new BigDecimal("5"), "片",
                today.plusDays(9).toString(), 1, 1)));
        when(profileMedicines.findExpiringByProfile("p1", 30)).thenReturn(List.of(
            new com.example.medremind.repository.ProfileMedicineRepository.ProfileMedicineRow(
                "med-1", "p1", null, "档案药品", "6901234567892", "0.25g", "B123",
                today.plusDays(3).toString(), "ACTIVE", "2026-12-01T10:00:00",null,null)));

        ReminderDtos.ExpiringResponse result = service.expiring(user, "p1", 30);

        assertThat(result.items()).hasSize(2);
        // 按剩余天数升序：档案药品 3 天在前，计划药品 9 天在后
        assertThat(result.items().get(0).medicineName()).isEqualTo("档案药品");
        assertThat(result.items().get(0).source()).isEqualTo("MEDICINE");
        assertThat(result.items().get(0).planId()).isEqualTo("pm-med-1");
        assertThat(result.items().get(1).source()).isEqualTo("PLAN");
        assertThat(result.items().get(1).planId()).isEqualTo("plan1");
    }

    @Test void timingUsesRootAndActualQuantityEvenAcrossMonth() {
        var rows=List.of(task("root","a","2026-11-30","POSTPONED",null),
            task("child","a","2026-12-01","COMPLETED","root"),
            task("b","a","2026-11-29","COMPLETED",null),
            task("c","a","2026-11-28","COMPLETED",null),
            task("miss","a","2026-11-27","MISSED",null));
        when(reminders.findTasksBetween(eq("p1"),any(),any())).thenReturn(rows);
        when(reminders.findTasksOfPlans(anyList())).thenReturn(rows);
        when(reminders.intakeFacts("p1")).thenReturn(List.of(
            intake("child","TAKEN","2026-12-01T08:00","2"),
            intake("b","TAKEN","2026-11-29T08:30","1"),
            intake("c","PARTIAL","2026-11-28T08:00","0.5")));
        var r=service.statistics(user,"p1",null,"2026-11-30",null);
        assertThat(r.summary().onTimeRate()).isEqualTo(25.0);
        assertThat(r.summary().missedRate()).isEqualTo(25.0);
        assertThat(r.summary().late()).isOne();
        assertThat(r.summary().partial()).isOne();
        assertThat(r.plans().get(0).consumed()).isEqualByComparingTo("3.5");
        assertThat(service.csv(user,"p1",null,"2026-11-30",null)).contains("25.0,25.0,75.0");
        assertThat(service.statistics(user,"p1",null,"2026-12-01",null).summary().expected()).isZero();
        verify(profiles,times(3)).requirePermission(user,"p1","VIEW_MEDICATION_RECORDS");
    }

    private ReminderRepository.Intake intake(String id,String action,String at,String amount) {
        return new ReminderRepository.Intake(id,action,java.time.LocalDateTime.parse(at),new java.math.BigDecimal(amount),"片");
    }

    @Test
    void csvHasBomHeadersAndDisclaimer() {
        when(reminders.findTasksBetween(eq("p1"), any(), any())).thenReturn(List.of());
        String csv = service.csv(user, "p1", "2026-11-20", "2026-11-23", 60);
        assertThat(csv).startsWith("\uFEFF");
        assertThat(csv).contains("档案,统计区间,药品,用法,已处理次数,已服次数,漏服次数,跳过次数");
        assertThat(csv).contains("未登记不代表未服药");
    }

    @Test void missingStartUsesCalendarMonthOfEndForReportAndCsv() {
        var report = service.statistics(user, null, null, "2024-02-29", null);
        assertThat(report.from()).isEqualTo("2024-02-01");
        assertThat(report.to()).isEqualTo("2024-02-29");
        var current = service.statistics(user, null, null, null, null);
        assertThat(current.from()).isEqualTo(LocalDate.now().withDayOfMonth(1).toString());
        assertThat(current.to()).isEqualTo(LocalDate.now().toString());
        service.csv(user, null, null, "2024-02-29", null);
        when(profiles.resolveCurrentProfileId(user)).thenReturn(null);
        assertThat(service.statistics(user, null, null, "2024-02-29", null).from()).isEqualTo("2024-02-01");
        verify(reminders, times(2)).findTasksBetween(eq("p1"), eq(LocalDate.of(2024,2,1).atStartOfDay()), any());
    }
}
