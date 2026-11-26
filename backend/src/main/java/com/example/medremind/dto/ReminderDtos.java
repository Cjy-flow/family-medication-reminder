package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;

import java.util.List;

/**
 * 用药提醒的对外结构。
 *
 * 字段与 frontend/src/api/reminders.js 的调用方（视图与 store）一致；
 * 字段级契约的事实来源是 frontend/src/mock/services.js 的提醒实现——前端视图是照着它的返回结构写的。
 *
 * 注意：像 postponeCount / doseOriginAt 这类字段库里并没有列，是每次读取时按
 * 「延后谱系」算出来的派生值。它们是前端能否正确渲染"还可延后几次""能否取消延后"的唯一依据，
 * 所以宁可每次算，也不在任务表上冗余一份状态——冗余的状态一旦漏更新，
 * 表现是按钮点了没反应，比算得慢难查得多。
 */
public final class ReminderDtos {
    private ReminderDtos() { }

    public record ReminderItem(
        String id,
        String planId,
        String profileId,
        String medicineId,
        String medicineName,
        String dosageText,
        String frequencyText,
        /** SELF_OTC / GUARDIAN_OTC / DOCTOR_PRESCRIPTION / SPECIAL_PROOF */
        String sourceType,
        String sourceLabel,
        /** ISO-8601（本地时间，不带时区后缀）：库里的 scheduled_at 存的就是本地时间 */
        String scheduledAt,
        /** PENDING / POSTPONED / COMPLETED / MISSED / SKIPPED；列表不会出现 CANCELLED */
        String status,
        String postponedUntil,
        String sourceTaskId,

        String startDate,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer durationDays,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer intervalDays,

        String profileName,
        // ---- 以下为派生字段，库里无对应列 ----
        int postponeCount,
        int postponeRemaining,
        String doseOriginAt,
        String postponeTargetAt,
        boolean cancelPostponeAllowed,
        @JsonInclude(JsonInclude.Include.NON_NULL) String cancelPostponeReason,
        String planStartDate,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer planDurationDays,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer planIntervalDays,
        @JsonInclude(JsonInclude.Include.NON_NULL) String planDeletedAt) { }

    /* ------------------------------- 写操作入参 ------------------------------- */

    /** 创建 OTC 提醒。frequencyText 不由客户端提供：它由间隔与时间点数推导，两处各写一份必然会对不上 */
    public record CreateOtcRequest(
        @NotBlank(message = "请选择用药档案") String profileId,
        @NotBlank(message = "请选择药品") String medicineId,
        String dosageText,
        @NotEmpty(message = "请至少选择一个服药时间") List<String> times,
        String startDate,
        Integer durationDays,
        Integer intervalDays) { }

    public record CreateOtcResponse(String planId, List<ReminderItem> tasks) { }

    /** 服药动作。postponeMinutes 仅 POSTPONED 有效；missedMinutes 由前端带本机偏好，缺省按服务端默认窗口 */
    public record ActionRequest(
        @NotBlank(message = "缺少服药动作") String action,
        Integer postponeMinutes,
        Integer missedMinutes,
        String note) { }

    public record MedicationRecordView(
        String id,
        String reminderTaskId,
        String profileId,
        String medicineName,
        String action,
        String actorName,
        String actorRole,
        String actualAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String note,
        String profileName) { }

    /**
     * 动作结果。
     * newTask 仅在延后时非空——延后不改时间，而是另生成一条新任务，
     * 前端据此把界面指向新的待服药条目。
     */
    public record ActionResult(ReminderItem task, MedicationRecordView record, ReminderItem newTask) { }

    public record CancelPostponeRequest(Integer missedMinutes) { }

    /** cancelledTasks 是 'HH:mm' 文案数组而非 id：界面上要显示"已作废了哪几次延后" */
    public record CancelPostponeResult(ReminderItem task, String revertedTo, List<String> cancelledTasks) { }

    public record UpdatePlanMedicineRequest(@NotBlank(message = "请选择药品") String medicineId) { }

    /** 换药结果。替换前后的药名都返回，前端据此给出"从 X 改为 Y"的反馈 */
    public record UpdatePlanMedicineResponse(String planId, boolean changed, String medicineName, String previousName) { }

    /** 删除计划：cancelled 是作废的待服剂次数，keptFacts 是已处理过、原样保留的时点 */
    public record DeletePlanResult(String planId, boolean deleted, String medicineName, int cancelled, List<String> keptFacts) { }

    /* ------------------------------ 修改时间与周期 ------------------------------ */

    /**
     * 修改单条提醒。
     *
     * 与 mock 的返回结构有一处**已知差异**：mock 是 `{...task, changed, changes}` 的扁平结构，
     * 这里把任务放在 task 字段下（Java 无法在运行时给对象展开字段）。
     * 前端的详情页只读 changed/changes 做提示，因此没有实际影响，
     * 但将来若有人直接取 `res.scheduledAt`，需要改成 `res.task.scheduledAt`。
     */
    public record UpdateTaskRequest(
        @Pattern(regexp = "^\\d{1,2}:\\d{2}$", message = "时间格式应为 HH:mm") String time,
        String dosageText) { }

    public record UpdateTaskResponse(ReminderItem task, boolean changed, List<String> changes) { }

    public record UpdatePlanRequest(
        @NotEmpty(message = "请至少选择一个服药时间") List<String> times,
        String dosageText) { }

    /** added=新建的剂次，restored=复活的剂次（曾因缩短周期被作废），keptFacts=因已处理而保留的时点 */
    public record UpdatePlanResult(String planId, boolean changed, List<String> changes,
                                   int added, int restored, int cancelled, List<String> keptFacts) { }

    public record UpdateCycleRequest(
        @Min(value = 1, message = "持续天数需要在 1 ~ 365 天之间")
        @Max(value = 365, message = "持续天数需要在 1 ~ 365 天之间") int durationDays,
        Integer intervalDays) { }

    public record UpdateCycleResult(String planId, boolean changed, String startDate, int durationDays,
                                    int intervalDays, int added, int restored, int cancelled,
                                    List<String> keptFacts) { }

    /* --------------------------------- 服药日历 -------------------------------- */

    /** 格子里的一个标记：环色=计划，芯色=该计划当天汇总状态 */
    public record CalendarPlanMark(String planId, String color, String status, int doses, int taken) { }

    public record CalendarItem(String id, String planId, String scheduledAt, String medicineName,
                               String dosageText, String status) { }

    public record CalendarDay(String date, int dayNumber, int expected, int taken, int missed, int skipped,
                              int pending, String status,
                              List<CalendarPlanMark> planMarks, List<CalendarItem> items) { }

    public record CalendarPlan(String planId, String medicineName, String sourceLabel, String color,
                               String frequencyText, int intervalDays, String startDate,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Integer durationDays,
                               List<String> times, String dosageText, String medicineId,
                               int pendingCount, boolean deleted, boolean canEdit,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String blockReason) { }

    public record CalendarRange(String firstMonth, String lastMonth) { }

    /** rate 为百分比、保留一位小数；expected 为 0 时为 null，而不是 0——0% 和"没有应服"是两回事 */
    public record CalendarSummary(int expected, int taken, int missed, int skipped, int pending,
                                  int activeDays, @JsonInclude(JsonInclude.Include.NON_NULL) Double rate) { }

    public record CalendarResponse(String month, List<CalendarDay> days, List<CalendarPlan> plans,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) CalendarRange range,
                                   CalendarSummary summary) { }
}
