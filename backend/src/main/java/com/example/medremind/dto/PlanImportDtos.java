package com.example.medremind.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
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
        boolean customOtcConfirmed) { }
    public record ManualRequest(String profileId, boolean doctorMode, @NotBlank @Size(max=12000) String text, boolean familyMode) { }
    public record ConfirmRequest(
        @AssertTrue(message="请先核对并确认计划内容") boolean confirmed,
        @Size(max=64) String recipientUsername,
        @NotEmpty @Size(max=12) List<@Valid Candidate> plans,
        @Size(max=36) String replacesPlanId) { }
    public record AcceptRequest(@NotBlank String profileId, @AssertTrue boolean confirmed) { }
    public record Draft(String id, String originalText, String sourceType, String model,
                        Object candidates, boolean imageAvailable) { }
    public record ConfirmResult(List<String> planIds, String inviteCode, String expiresAt, String recipientUsername, String codeType) {
        public ConfirmResult(List<String> planIds,String inviteCode,String expiresAt) {this(planIds,inviteCode,expiresAt,null,null);}
    }
}
