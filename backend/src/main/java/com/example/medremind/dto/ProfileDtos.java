package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 用药档案的对外数据结构。
 *
 * 字段与小程序 miniprogram/utils/api.js 的调用约定保持一致。
 * 注：Web 用户业务视图已下线，frontend/src/mock/services.js 不再是字段契约的事实来源；
 * 新增字段以本文件与 docs/api-contract.md 为准。
 */
public final class ProfileDtos {
    private ProfileDtos() { }

    /** 性别码：图一只有男/女；列可空表示历史数据未填写，不需要第三个码。允许空串是为了更新接口的 ''=清空 */
    public static final String GENDER_REGEX = "(MALE|FEMALE)?";

    /** 被照护家属关系码（15 项），与 V39 的 CHECK 及小程序 format.js 保持一致；允许空串供更新清空 */
    public static final String DEPENDENT_RELATION_REGEX =
          "(FATHER|MOTHER|HUSBAND|WIFE|SON|DAUGHTER"
        + "|OLDER_BROTHER|YOUNGER_BROTHER|OLDER_SISTER|YOUNGER_SISTER"
        + "|PATERNAL_GRANDFATHER|PATERNAL_GRANDMOTHER"
        + "|MATERNAL_GRANDFATHER|MATERNAL_GRANDMOTHER|OTHER)?";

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
        // 档案对应人员的姓名，与档案名称（用于区分多份档案）是两个概念
        String personName,
        String birthDate,
        // 人口学字段：性别 / 身高（厘米，保留两位小数）/ 被照护家属关系码
        String gender,
        String heightCm,
        String weightKg,
        String dependentRelation,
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
        List<String> editableFields,
        /**
         * 当前账号在这份档案上仍有效的授权码；本人的档案返回空数组（本人天然拥有全部权限）。
         *
         * 下发它是为了让「为家人代录」能列出"我有代建计划权限的家人"，
         * 而不是让前端去猜——权限判定只有服务端一处。
         */
        List<String> authorizations,
        /** 是否处于有效照护关系中：前端据此展示「该档案处于照护管理中」与联系照护人入口 */
        boolean careManaged,
        /** 当前账号在 structurally 修改上是否受限（即使部分开放也提示照护管理状态） */
        boolean careRestricted,
        String careNotice,
        List<String> caregiverNames,
        boolean canViewReminders,
        boolean canAddPlan) { }

    public record CreateProfileRequest(
        // 姓名必填：档案要能对应到一个具体的人，而不是只有一个档案标题
        @NotBlank(message = "请填写姓名")
        @Size(max = 50, message = "姓名不能超过 50 字")
        String personName,

        // 不填按 SELF 处理，与前端行为一致；只保留本人型与被照护型
        @Pattern(regexp = "SELF|DEPENDENT", message = "档案类型不合法")
        String profileType,

        String birthDate,

        // 性别必填；@Pattern 对 null 放行，但 @NotBlank 要求显式选择
        @NotBlank(message = "请选择性别")
        @Pattern(regexp = GENDER_REGEX, message = "性别不合法")
        String gender,

        // 选填，服务层校验小数位数和范围
        String heightCm,
        String weightKg,

        // 家属关系：@Pattern 对 null 放行（SELF 不传）；DEPENDENT 必填由服务层条件校验
        @Pattern(regexp = DEPENDENT_RELATION_REGEX, message = "家属关系不合法")
        String dependentRelation,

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
        String creationReason,
        @Size(max = 36) String draftId) { }

    public record DraftForm(
        @Size(max = 14) java.util.Map<String, @Size(max = 2000) String> form,
        @Size(max = 5) List<@Size(max = 20) String> medicalTags,
        @Size(max = 5) List<@Size(max = 20) String> allergyTags) { }
    public record DraftSummary(String id, String displayName) { }
    public record DraftResponse(String id, DraftForm data) { }

    /**
     * 修改请求。字段可缺省表示"本次不改这一项"，
     * 服务层逐字段比对后只更新真正变化的字段，并把「哪一项从什么改成什么」写入审计。
     */
    public record UpdateProfileRequest(
        // null = 本次不改；只接受 SELF / DEPENDENT（null 放行，供不涉及类型的编辑）
        @Pattern(regexp = "SELF|DEPENDENT", message = "档案类型不合法")
        String profileType,
        String displayName,
        @Size(max = 50, message = "姓名不能超过 50 字")
        String personName,
        String birthDate,
        String medicalHistory,
        String allergyHistory,
        String emergencyContactName,
        String emergencyContactPhoneMasked,
        // null = 本次不改；'' = 清空（性别/关系除外：DEPENDENT 的关系不允许清空）
        @Pattern(regexp = GENDER_REGEX, message = "性别不合法")
        String gender,
        String heightCm,
        String weightKg,
        @Pattern(regexp = DEPENDENT_RELATION_REGEX, message = "家属关系不合法")
        String dependentRelation) { }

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
        String personName,
        String birthDate,
        String gender,
        String heightCm,
        String weightKg,
        String dependentRelation,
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
        List<String> authorizations,
        boolean changed,
        List<String> changes,
        boolean careManaged,
        boolean careRestricted,
        String careNotice,
        List<String> caregiverNames,
        boolean canViewReminders,
        boolean canAddPlan) { }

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
