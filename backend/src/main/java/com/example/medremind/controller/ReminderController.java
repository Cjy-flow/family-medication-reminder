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
     */
    @GetMapping
    public List<ReminderDtos.ReminderItem> list(@AuthenticationPrincipal User user,
                                               @RequestParam(required = false) String profileId,
                                               @RequestParam(required = false) String status) {
        return reminders.list(user, profileId, status);
    }

    /**
     * 创建 OTC 提醒。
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
     * 路径 /calendar 必须放在 /{id} 之类的路径变量之前实现——这里没有 GET /{id}，
     * 所以不存在被吃掉的问题；记下来是因为将来若补上详情接口，顺序就重要了。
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
    public ReminderDtos.PausePlanResult pausePlan(@AuthenticationPrincipal User user, @PathVariable String planId) {
        return reminders.pausePlan(user, planId);
    }

    /**
     * 恢复已暂停的计划：按排期规则重算；暂停期间错过的剂次记为跳过（不算漏服）。
     */
    @PostMapping("/plans/{planId}/resume")
    public ReminderDtos.ResumePlanResult resumePlan(@AuthenticationPrincipal User user, @PathVariable String planId) {
        return reminders.resumePlan(user, planId);
    }

    /**
     * 开启保存时未启用提醒的计划：按 schedule_rule 排期；已过去的时刻记为跳过。
     * 与 /resume 分开，是因为"未启用"与"已暂停"是两种状态，前端需要不同的操作入口与文案。
     */
    @PostMapping("/plans/{planId}/enable")
    public ReminderDtos.ResumePlanResult enablePlan(@AuthenticationPrincipal User user, @PathVariable String planId) {
        return reminders.enablePlan(user, planId);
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
