package com.example.medremind.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;

public final class PlanImportDtos {
    private PlanImportDtos() { }
    public record Candidate(
        @Size(max=36) String medicineId,
        @NotBlank @Size(max=160) String medicineName,
        @NotBlank @Size(max=200) String dosageText,
        @NotEmpty @Size(max=8) List<@Pattern(regexp="^([01]\\d|2[0-3]):[0-5]\\d$") String> times,
        @NotBlank String startDate,
        @NotNull @Min(1) @Max(365) Integer durationDays,
        @NotNull @Min(1) @Max(30) Integer intervalDays,
        boolean customOtcConfirmed,

        // 库存与有效期选填：与「新建用药提醒」共用同一组字段，核对草稿时填了才落库。
        // 模型提取不会产出这些值，它们只来自用户手填，所以不参与 validatePlans 的必填校验。
        @DecimalMin(value="0.01", message="单次剂量需大于 0")
        @DecimalMax(value="100000", message="单次剂量超出合理范围")
        BigDecimal doseAmount,
        @Size(max=16) String doseUnit,
        @DecimalMin(value="0.01", message="药盒数量需大于 0")
        @DecimalMax(value="100000", message="药盒数量超出合理范围")
        BigDecimal totalQuantity,
        @Size(max=16) String quantityUnit,
        @Pattern(regexp="\\d{4}-\\d{2}-\\d{2}", message="有效期格式应为 yyyy-MM-dd")
        String expiryDate) { }
    public record ManualRequest(String profileId, boolean doctorMode, @NotBlank @Size(max=12000) String text, boolean familyMode) { }
    /** 纯文本资料的提取请求：小程序没有本地文件可传，走 JSON 比硬拼 multipart 更稳 */
    public record ExtractTextRequest(
        @Size(max=36) String profileId,
        boolean familyMode,
        @NotBlank String sourceType,
        @NotBlank @Size(max=12000) String text,
        @AssertTrue(message="请先确认允许将本次资料发送到配置的外部模型") boolean consent) { }
    public record ConfirmRequest(
        @AssertTrue(message="请先核对并确认计划内容") boolean confirmed,
        @Size(max=64) String recipientUsername,
        @NotEmpty @Size(max=12) List<@Valid Candidate> plans,
        @Size(max=36) String replacesPlanId,
        /**
         * 保存时是否立即开启提醒。缺省（null）按 true 处理：老版本客户端没有这个选项，
         * 原来"确认即开始提醒"的行为不能因为新增勾选框而悄悄改变。
         */
        Boolean startReminder) { }
    public record AcceptRequest(@NotBlank String profileId, @AssertTrue boolean confirmed) { }
    public record Draft(String id, String originalText, String sourceType, String model,
                        Object candidates, boolean imageAvailable) { }

    /**
     * 待核对草稿的摘要行。只给恢复编辑需要的定位信息，不回传候选内容——
     * 完整内容由「继续编辑」时的 GET /plan-imports/{id} 按需取。
     */
    public record DraftSummary(
        String id,
        String sourceType,
        String purpose,
        String profileId,
        String createdAt,
        @Size(max=80) String summary,
        int candidateCount,
        boolean imageAvailable) { }

    /** 丢弃草稿的结果：回显被清理的内容规模，前端用来提示"图片与原文已一并清除" */
    public record DiscardResult(String id, String status, boolean imageCleared) { }

    public record ConfirmResult(List<String> planIds, String inviteCode, String expiresAt, String recipientUsername, String codeType) {
        public ConfirmResult(List<String> planIds,String inviteCode,String expiresAt) {this(planIds,inviteCode,expiresAt,null,null);}
    }
}
