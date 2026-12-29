package com.example.medremind.dto;

import com.example.medremind.dto.PlanImportDtos.Candidate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 补充或调整用药计划前的冲突预检。
 *
 * conflicts 为同一药品在同一时段重叠，服务端保存时也会拦截；
 * warnings 为药效相互作用或跨周期衔接间隔不足，只提示、不阻断，由用户核对后决定是否继续。
 */
public final class PlanConflictDtos {
    private PlanConflictDtos() { }

    public record CheckRequest(
        @NotBlank @Size(max = 36) String profileId,
        @Size(max = 36) String excludePlanId,
        @NotEmpty @Size(max = 12) List<@Valid Candidate> plans) { }

    public record Warning(
        String code,
        String level,
        String title,
        String message,
        String medicineName,
        String otherMedicineName,
        String startedAt,
        String endedAt) { }

    public record CheckResponse(
        List<Warning> conflicts,
        List<Warning> warnings,
        String disclaimer) { }
}