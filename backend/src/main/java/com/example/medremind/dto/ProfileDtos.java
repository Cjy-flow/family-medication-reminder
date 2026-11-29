package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 用药档案的对外数据结构。
 *
 * 字段与前端 frontend/src/api/profiles.js 的约定保持一致；字段级契约的事实来源是
 * frontend/src/mock/services.js 的 demoListProfiles / demoCreateProfile / demoUpdateProfile
 * （docs/api-contract.md 只登记了方法+路径，没有字段定义）。
 */
public final class ProfileDtos {
    private ProfileDtos() { }

    /**
     * 档案视图。
     *
     * isOwner / relationLabel / editableFields 由服务端计算后下发，而不是让前端自己判断：
     * 前端若自己算权限，就会出现"界面显示可编辑、后端拒绝"的不一致；
     * 且这三项直接暴露给前端，等于把权限规则写在两处，必然漂移。
     */
    public record ProfileResponse(
        String id,
        String profileType,
        String displayName,
        String birthDate,
        // 病史与过敏史只给"能看档案"的人；前端的相互作用与问答提示都依赖这两项
        String medicalHistory,
        String allergyHistory,
        String ownerUserId,
        String primaryContactUserId,
        String emergencyContactName,
        String emergencyContactPhoneMasked,
        String creationReason,
        String status,

        // 必须显式指定 JSON 名：Jackson 处理 record 的布尔成员时会把访问器 isOwner()
        // 当作 getter，属性名有被推断成 owner 的可能。那样前端读 isOwner 会拿到 undefined，
        // 而且不报错——界面表现为"所有者标识消失"，最难查的一类问题。
        @JsonProperty("isOwner") boolean isOwner,

        String relationLabel,
        List<String> editableFields) { }

    public record CreateProfileRequest(
        @NotBlank(message = "请填写档案名称")
        @Size(max = 100, message = "档案名称不能超过 100 字")
        String displayName,

        // 不填按 SELF 处理，与前端行为一致
        @Pattern(regexp = "SELF|DEPENDENT|MIXED", message = "档案类型不合法")
        String profileType,

        String birthDate,

        @Size(max = 2000, message = "病史不能超过 2000 字")
        String medicalHistory,

        @Size(max = 1000, message = "过敏史不能超过 1000 字")
        String allergyHistory,

        @Size(max = 100, message = "紧急联系人不能超过 100 字")
        String emergencyContactName,

        @Size(max = 32, message = "联系方式不能超过 32 字")
        String emergencyContactPhoneMasked,

        // 创建原因必填并写入审计：档案归属与建立依据必须可追溯
        @NotBlank(message = "请填写创建原因，供审计留痕")
        @Size(max = 300, message = "创建原因不能超过 300 字")
        String creationReason) { }

    /**
     * 修改请求。字段可缺省表示"本次不改这一项"，
     * 服务层逐字段比对后只更新真正变化的字段，并把「哪一项从什么改成什么」写入审计。
     */
    public record UpdateProfileRequest(
        String displayName,
        String birthDate,
        String medicalHistory,
        String allergyHistory,
        String emergencyContactName,
        String emergencyContactPhoneMasked) { }

    /**
     * 修改结果。
     *
     * 刻意与 ProfileResponse 保持同样的扁平字段：前端是 `{...profile, changed, changes}` 的用法，
     * 嵌套一层会让它取不到 changed。changed 为 false 时不写审计。
     */
    public record UpdateProfileResponse(
        String id,
        String profileType,
        String displayName,
        String birthDate,
        String medicalHistory,
        String allergyHistory,
        String ownerUserId,
        String primaryContactUserId,
        String emergencyContactName,
        String emergencyContactPhoneMasked,
        String creationReason,
        String status,
        // 同 ProfileResponse：必须显式指定 JSON 名，否则前端读到的 isOwner 会是 undefined
        @JsonProperty("isOwner") boolean isOwner,
        String relationLabel,
        List<String> editableFields,
        boolean changed,
        List<String> changes) { }

    /**
     * 切换当前用药档案（POST /me/current-profile）。
     *
     * 只接收 profileId：能不能切由服务端判定，前端明确不做权限推断，
     * 所以请求体里没有、也不该有任何表示权限的字段。
     */
    public record SwitchProfileRequest(@NotBlank String profileId) { }

    /** 切换结果。前端只用 profileId；另两项便于切换后立刻给出"已切换到 X"的反馈 */
    public record SwitchProfileResponse(String profileId, String profileType, String displayName) { }
}
