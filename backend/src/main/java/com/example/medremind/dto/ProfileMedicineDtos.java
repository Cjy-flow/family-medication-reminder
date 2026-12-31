package com.example.medremind.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 档案内药品资料的对外数据结构。
 *
 * 字段只覆盖开题要求：药名、条码、规格、批号、有效期。不引入库存字段
 * （属于用药计划语义，已在 medication_plans），不引入非开题字段。
 */
public final class ProfileMedicineDtos {
    private ProfileMedicineDtos() { }

    /** 档案内药品视图 */
    public record ProfileMedicineResponse(
        String id,
        String profileId,
        String medicineId,
        String displayName,
        String barcode,
        String spec,
        String batchNo,
        String expiryDate,
        String status,
        String createdAt, String intendedPopulation, String usageNote) { }

    /** 新增：name 必填，其余可空（目录未收录时全部手填） */
    public record CreateProfileMedicineRequest(
        @NotBlank(message = "请填写药品名称")
        @Size(max = 160, message = "药品名称不能超过 160 字")
        String displayName,

        @Size(max = 64, message = "药品编号不合法")
        String medicineId,

        @Size(max = 64, message = "条码不能超过 64 字")
        String barcode,

        @Size(max = 120, message = "规格不能超过 120 字")
        String spec,

        @Size(max = 64, message = "批号不能超过 64 字")
        String batchNo,

        String expiryDate,
        @Size(max=160) String intendedPopulation,
        @Size(max=240) String usageNote) { }

    /**
     * 修改：字段缺省（null）表示本次不改；显式传空串表示清空。
     * 与 UpdateProfileRequest 的空值语义保持一致。
     */
    public record UpdateProfileMedicineRequest(
        String displayName,
        String barcode,
        String spec,
        String batchNo,
        String expiryDate,
        @Size(max=160) String intendedPopulation,
        @Size(max=240) String usageNote) { }
}
