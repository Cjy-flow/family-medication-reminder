package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 医生资质自助申请与档案的数据结构。
 *
 * 字段与 frontend/src/api/doctor.js、DoctorApplyView.vue 的读取方式保持一致：
 * 页面读 applyRole 决定"这一份申请是哪个身份"，读 institutions[0].institutionName 回填机构。
 */
public final class DoctorDtos {
    private DoctorDtos() { }

    /**
     * 提交资质申请。
     *
     * applyRole 允许为空：老版本前端不会带这个字段，按 DOCTOR 处理；
     *
     * credentialNumber 是明文证号，服务层只留后四位做掩码，不落库原文。
     */
    public record ApplyRequest(
        String applyRole,
        @NotBlank(message = "请填写真实姓名") @Size(max = 100) String realName,
        @NotBlank(message = "请填写科室") @Size(max = 100) String department,
        @NotBlank(message = "请填写职称") @Size(max = 100) String title,
        @NotBlank(message = "请填写执业证号") @Size(max = 64) String credentialNumber,
        @NotBlank(message = "请选择执业机构") @Size(max = 160) String institutionName,
        @Size(max = 36) String proofFileId,
        @Size(max = 36) String institutionId) { }

    /**
     * 机构绑定。
     *
     * isPrimary 必须显式指定 JSON 名：Jackson 处理 record 的布尔成员时会把访问器
     * 当成 getter，属性名可能被推断成 primary，前端读 isPrimary 就会拿到 undefined。
     */
    public record InstitutionBinding(
        String id,
        String institutionId,
        String institutionName,
        @JsonProperty("isPrimary") boolean isPrimary,
        String status) { }

    /**
     * 可选的执业机构。
     *
     * 下发给申请页而不是让前端写死一份名单：写死的名单和库里的机构迟早会错开，
     * 那时用户选了一个不存在的机构，提交才收到"机构不存在"，而页面上根本没法改对。
     */
    public record InstitutionOption(String id, String name, String institutionCode, String institutionType) { }

    /**
     * 医生资质视图。
     *
     * status = NOT_SUBMITTED 表示还没提交过；此时其余字段为空、institutions 为空数组，
     * 页面据此展示"尚未提交"的空态，而不是渲染一堆空白行。
     */
    public record ProfileResponse(
        String status,
        String applyRole,
        String realName,
        String department,
        String title,
        @JsonInclude(JsonInclude.Include.NON_NULL) String credentialNumberMasked,
        @JsonInclude(JsonInclude.Include.NON_NULL) String validFrom,
        @JsonInclude(JsonInclude.Include.NON_NULL) String validTo,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reviewComment,
        List<InstitutionBinding> institutions) { }
}
