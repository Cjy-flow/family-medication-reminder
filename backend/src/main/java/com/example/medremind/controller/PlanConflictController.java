package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.PlanConflictDtos;
import com.example.medremind.service.PlanConflictService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reminders/plan-conflicts")
public class PlanConflictController {

    private final PlanConflictService conflicts;

    public PlanConflictController(PlanConflictService conflicts) {
        this.conflicts = conflicts;
    }

    /** 保存或发送计划前预检：同一周期药名/药效冲突、跨周期同药间隔、换药衔接副作用 */
    @PostMapping("/check")
    public PlanConflictDtos.CheckResponse check(@AuthenticationPrincipal User user,
                                                @Valid @RequestBody PlanConflictDtos.CheckRequest req) {
        return conflicts.check(user, req);
    }
}