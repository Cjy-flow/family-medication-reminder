package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.service.ReminderService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 用药提醒接口。路径与 frontend/src/api/reminders.js 保持一致。
 *
 * 列表返回**裸数组**而不是分页包装：前端 store 直接按数组处理，
 * 而当前数据量（一个档案一天几剂）也远不需要分页。将来要分页时再加包装，
 * 而不是现在就给所有调用方套一层解包的负担。
 */
@RestController
@RequestMapping("/api/v1/reminders")
public class ReminderController {

    private final ReminderService reminders;

    public ReminderController(ReminderService reminders) {
        this.reminders = reminders;
    }

    /**
     * @param profileId 可选，缺省取当前档案
     * @param status    可选，PENDING / POSTPONED / COMPLETED / MISSED / SKIPPED
     * @param from      可选，YYYY-MM-DD，只返回 scheduled_at >= from 的剂次；
     *                  缺省维持「今天及以后」的今日待办口径（首页等调用方不受影响）
     */
    @GetMapping("/family")
    public List<ReminderDtos.ReminderItem> family(@AuthenticationPrincipal User user,
                                                  @RequestParam(required = false) String profileId,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String through) {
        return reminders.family(user, profileId, from, through);
    }

    @GetMapping
    public List<ReminderDtos.ReminderItem> list(@AuthenticationPrincipal User user,
                                               @RequestParam(required = false) String profileId,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(required = false) String from) {
        return reminders.list(user, profileId, status, from);
    }

    /**
     * 创建用药提醒（处方药与非处方药均可）。
     *
     * 同一档案同一药品在同一时间段已有计划时返回 409 且 code=PLAN_CONFLICT——
     * 前端按 code 分支（而不是匹配文案），因为它要据此把"该怎么改"的说明常驻在表单里。
     * 只匹配文案的话，改动一个字就会让那条分支静默失效。
     */
    @PostMapping("/otc")
    public ReminderDtos.CreateOtcResponse createOtc(@AuthenticationPrincipal User user,
                                                   @Valid @RequestBody ReminderDtos.CreateOtcRequest req) {
        return reminders.createOtc(user, req);
    }

    /**
     * 服药动作：TAKEN / PARTIAL / MISSED / SKIPPED / POSTPONED。
     * 延后会返回 newTask（新的待服药载体），前端据此把界面指向新的条目。
     */
    @PostMapping("/{id}/actions")
    public ReminderDtos.ActionResult act(@AuthenticationPrincipal User user,
                                        @PathVariable String id,
                                        @Valid @RequestBody ReminderDtos.ActionRequest req) {
        return reminders.act(user, id, req);
    }

    @PutMapping("/{id}/intake")
    public ReminderDtos.ReminderItem correctIntake(@AuthenticationPrincipal User user, @PathVariable String id,
                                                   @RequestBody ReminderDtos.CorrectIntakeRequest req) {
        return reminders.correctIntake(user, id, req);
    }

    @GetMapping("/plans/{id}/inventory")
    public java.util.Map<String,Object> inventory(@AuthenticationPrincipal User user, @PathVariable String id,
            @RequestParam String profileId, @RequestParam String medicineId) {
        return reminders.inventory(user,id,profileId,medicineId,null);
    }

    @PutMapping("/plans/{id}/inventory")
    public java.util.Map<String,Object> saveInventory(@AuthenticationPrincipal User user, @PathVariable String id,
            @RequestParam String profileId, @RequestParam String medicineId,
            @RequestBody com.example.medremind.service.PlanInventoryService.Edit edit) {
        return reminders.inventory(user,id,profileId,medicineId,edit);
    }

    @PostMapping("/plans/{id}/stock")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void refill(@AuthenticationPrincipal User user, @PathVariable String id, @RequestBody ReminderDtos.RefillRequest req) {
        reminders.refill(user, id, req);
    }

    /**
     * 取消延后：恢复到原定时间，并作废延后产生的载体。
     * missedMinutes 由前端带本机偏好；缺省时按服务端默认窗口判定。
     */
    @PostMapping("/{id}/postpone/cancel")
    public ReminderDtos.CancelPostponeResult cancelPostpone(@AuthenticationPrincipal User user,
                                                           @PathVariable String id,
                                                           @RequestBody(required = false) ReminderDtos.CancelPostponeRequest req) {
        return reminders.cancelPostpone(user, id, req == null ? null : req.missedMinutes());
    }

    /** 改单条提醒的时间（可同时改剂量） */
    @PutMapping("/{id}")
    public ReminderDtos.UpdateTaskResponse updateTask(@AuthenticationPrincipal User user, @PathVariable String id,
                                                     @Valid @RequestBody ReminderDtos.UpdateTaskRequest req) {
        return reminders.updateTask(user, id, req);
    }

    /** 改计划的服药时间点 */
    @PutMapping("/plans/{planId}")
    public ReminderDtos.UpdatePlanResult updatePlan(@AuthenticationPrincipal User user, @PathVariable String planId,
                                                    @Valid @RequestBody ReminderDtos.UpdatePlanRequest req) {
        return reminders.updatePlan(user, planId, req);
    }

    /**
     * 调整周期：改持续天数与服药间隔。
     * 排期随之重算——缺失的补上、多余的作废、已处理过的原样保留。
     */
    @PutMapping("/plans/{planId}/cycle")
    public ReminderDtos.UpdateCycleResult updateCycle(@AuthenticationPrincipal User user, @PathVariable String planId,
                                                      @Valid @RequestBody ReminderDtos.UpdateCycleRequest req) {
        return reminders.updateCycle(user, planId, req);
    }

    /**
     * 服药日历聚合。
     *
     * 路径 /calendar 必须放在 GET /{id} 之前实现，否则会被路径变量吃掉；
     * 新增 GET 映射时都要遵守这个顺序。
     *
     * @param month 'YYYY-MM'，不合法时返回空日历（而不是偷偷换成当前月）
     * @param missedMinutes 漏服判定时长（用户本机偏好，5~1440 分钟）。
     *                      日历据此把过去日期上已过期未确认的剂次计为漏服；
     *                      服务端没有这个偏好的存储，缺省按 60 分钟处理。
     */
    @GetMapping("/calendar")
    public ReminderDtos.CalendarResponse calendar(@AuthenticationPrincipal User user,
                                                 @RequestParam(required = false) String profileId,
                                                 @RequestParam(required = false) String month,
                                                 @RequestParam(required = false) Integer missedMinutes) {
        return reminders.calendar(user, profileId, month, missedMinutes);
    }

    /**
     * 按任务 id 取单条提醒详情——消息中心的 /reminders/{taskId} 链接指向这里。
     *
     * 与列表接口不同，这里不做日期/状态过滤：被自动记为漏服的剂次时间已过去，
     * 用"今日待办"列表是找不到的。权限仍按任务所属档案校验，无权限按 404 处理。
     */
    @GetMapping("/{id}")
    public ReminderDtos.ReminderItem detail(@AuthenticationPrincipal User user, @PathVariable String id) {
        return reminders.detail(user, id);
    }

    /** 换药：只改计划上的药品，历史服药记录的药名快照不受影响 */
    @PutMapping("/plans/{planId}/medicine")
    public ReminderDtos.UpdatePlanMedicineResponse updatePlanMedicine(
            @AuthenticationPrincipal User user, @PathVariable String planId,
            @Valid @RequestBody ReminderDtos.UpdatePlanMedicineRequest req) {
        return reminders.updatePlanMedicine(user, planId, req.medicineId());
    }

    /**
     * 暂停计划：保留提醒配置，作废未来的待服剂次；已过期未确认的剂次照常走漏服逻辑。
     */
    @PostMapping("/plans/{planId}/pause")
    public ReminderDtos.PausePlanResult pausePlan(@AuthenticationPrincipal User user, @PathVariable String planId,
            @RequestParam(required=false) String profileId) {
        return reminders.pausePlan(user, planId, profileId);
    }

    /**
     * 恢复已暂停的计划：按排期规则重算；暂停期间错过的剂次记为跳过（不算漏服）。
     */
    @PostMapping("/plans/{planId}/resume")
    public ReminderDtos.ResumePlanResult resumePlan(@AuthenticationPrincipal User user, @PathVariable String planId,
            @RequestParam(required=false) String profileId) {
        return reminders.resumePlan(user, planId, profileId);
    }

    /**
     * 开启保存时未启用提醒的计划：按 schedule_rule 排期；已过去的时刻记为跳过。
     * 与 /resume 分开，是因为"未启用"与"已暂停"是两种状态，前端需要不同的操作入口与文案。
     */
    @PostMapping("/plans/{planId}/enable")
    public ReminderDtos.ResumePlanResult enablePlan(@AuthenticationPrincipal User user, @PathVariable String planId,
            @RequestParam(required=false) String profileId) {
        return reminders.enablePlan(user, planId, profileId);
    }

    /**
     * 紧急停止本计划的后续提醒：不删除计划、不改既定时间与剂量、不删历史；
     * 停止提醒不代表停止用药。被照护人本人始终可操作。
     */
    @PostMapping("/plans/{planId}/stop-reminder")
    public java.util.Map<String, Object> stopReminder(@AuthenticationPrincipal User user, @PathVariable String planId,
            @RequestParam(required=false) String profileId) {
        return reminders.stopPlan(user, planId, profileId);
    }

    /**
     * 删除计划（软删除）。
     * 待服剂次作废、已处理的剂次原样保留——删计划不该抹掉已经发生的事。
     */
    @DeleteMapping("/plans/{planId}")
    public ReminderDtos.DeletePlanResult deletePlan(@AuthenticationPrincipal User user, @PathVariable String planId) {
        return reminders.deletePlan(user, planId);
    }
}
