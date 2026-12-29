package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;

import java.util.List;

/**
 * 家庭与照护授权的对外结构。
 *
 * 字段与 frontend/src/api/family.js 的调用方一致；事实来源是 frontend/src/mock/services.js 的家庭实现。
 */
public final class FamilyDtos {
    private FamilyDtos() { }

    /**
     * 一条照护关系。
     *
     * relatedUserName / profileName 库里都没有列，是读取时 JOIN 出来的：
     * 它们是对外展示的事实描述，冗余成列反而会在改名后不一致。
     */
    public record RelationView(
        String id,
        String profileId,
        String relatedUserId,
        String relatedUserName,
        /** PARENT / CHILD / SPOUSE / RELATIVE / CAREGIVER */
        String relationType,
        /** ACTIVE / REVOKED */
        String status,
        String confirmedAt,
        List<String> authorizations,
        String profileName,
        /**
         * 当前查看者在这条关系里的身份：CAREGIVER（我是照护人）/ CARED（我是被照护人）。
         *
         * 同一条关系，两侧要展示的内容不同：照护人看的是被照护人的用药档案，
         * 被照护人看的是照护人的姓名、联系方式与关系。身份由服务端判定，
         * 前端不拿 relatedUserId 自己比对——否则两边的规则会各写一份。
         */
        String myRole,
        /** 照护人的掩码手机号；用户名注册的历史账号可能为空 */
        String relatedUserPhoneMasked,
        /** 被照护人姓名（档案 person_name），用于照护人视角的标题 */
        String profilePersonName,
        /** 档案类型：SELF / DEPENDENT */
        String profileType,
        /** 被照护人与照护人的具体关系（仅被照护型档案有值，如 FATHER） */
        String profileDependentRelation,
        /** 被照护人性别，用于照护人视角把 CHILD 反向显示成「爸爸 / 妈妈」 */
        String profileGender,
        /**
         * 我对这份被照护人档案已发送的用药计划（最近 5 份）。
         *
         * 发送后计划既不在我的计划列表里（它属于对方档案），消息中心也只有一条通知，
         * 照护人需要一个能回看"发过什么、对方收没收"的地方；这里直接挂在关系行上，
         * 避免前端为每条关系再发一次请求。被照护人视角恒为空数组。
         */
        List<SentPlanView> sentPlans,
        /**
         * 照护人允许被照护人自行修改的权限项（仅照护人设置、被照护人可见的例外授权）。
         * 与 authorizations（照护人获得的授权）分开，避免两个方向混在一个列表里。
         */
        List<String> selfEditPermissions) { }

    /** 已发送计划的最小展示信息；plans_json 里的完整候选不在这里下发 */
    public record SentPlanView(
        String id,
        List<String> medicineNames,
        int planCount,
        String createdAt,
        /** PENDING（待接收）/ ACCEPTED（已接收）/ EXPIRED（已过期） */
        String status,
        /** 发送时的选择：对方接收后是否立即开启提醒 */
        boolean startReminder) { }

    public record InvitationView(
        String id,
        String inviterName,
        /** 接受之前是邀请人填的称呼；接受之后仍保留，便于回看"当初请的是谁" */
        String inviteeName,
        String profileId,
        String profileName,
        String proposedRelation,
        String invitationCode,
        /** PENDING / ACCEPTED / REJECTED / EXPIRED / REVOKED */
        String status,
        /**
         * 当前请求者在这条邀请里的身份：INVITER（我发起的）/ INVITEE（已认领到我名下的）/ 缺省（都不是）。
         *
         * 由服务端判定，与 /accept 里校验"这条是不是发给你的"用的是**同一个**函数：
         * 页面能点的动作和接口允许的动作必须出自同一条规则，否则两边一旦漂开，
         * 就会重演"按钮在那里、点了却 403"——那正是把身份判断交给客户端去猜的代价。
         */
        @JsonInclude(JsonInclude.Include.NON_NULL) String myRole,
        String expiresAt,
        String createdAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String acceptedAt) { }

    /** inviteeName 是称呼而非账号：被邀请人可能还没有账号，接受时才会落到具体用户 */
    public record CreateInvitationRequest(
        @NotBlank(message = "请选择用药档案") String profileId,
        String inviteeName,
        String proposedRelation) { }

    /** decision = 'REJECTED' 表示拒绝，其它值（含缺省）一律视为接受，与前端行为保持一致 */
    public record RespondInvitationRequest(String decision) { }

    /**
     * 凭邀请码认领。
     *
     * 邀请时对方可能还没有账号，库里只有邀请人填的称呼，没有可比的账号 id。
     * 用"称呼 == 显示名"去认人，等于谁把名字改成那个称呼谁就能领走邀请；
     * 所以认领要看邀请人手上那个只有他知道、且一次性的码。
     */
    public record ClaimInvitationRequest(@NotBlank(message = "请输入邀请码") String code) { }

    /** 整体替换语义：提交什么就是什么，未提交的权限会被撤销（写 revoked_at，不删行） */
    public record UpdateAuthorizationsRequest(List<String> authorizations) { }

    /* ------------------------------ 家属发起的照护申请 ------------------------------ */

    /**
     * 一条照护申请。
     *
     * 与 InvitationView 的区别是方向：申请的发起人是家属（requester），处置人是档案主人（target）。
     * profileId 在审批前为空——申请人看不到对方的档案列表，共享哪一份由档案主人在审批时选定。
     */
    public record TransferPlan(String token, String medicineName, String dosage, String frequency,
                               List<String> times, String startDate, String endDate, String nextAt) { }

    public record SendPlansRequest(Boolean startReminder, List<String> planTokens) { }

    public record CareRequestView(
        String id,
        String requesterId,
        String requesterName,
        String targetUserId,
        String targetName,
        /** PARENT / CHILD / SPOUSE / RELATIVE / CAREGIVER：申请人相对档案主人的关系 */
        String relationType,
        String note,
        String requestCode,
        /** PENDING / APPROVED / REJECTED / REVOKED / EXPIRED */
        String status,
        @JsonInclude(JsonInclude.Include.NON_NULL) String profileId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String profileName,
        /** 申请人附带的代写档案；接收后共用原档案 */
        @JsonInclude(JsonInclude.Include.NON_NULL) String offeredProfileId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String offeredProfileName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String relationId,
        /** REQUESTER（我发起的）/ TARGET（待我处理的），由服务端判定 */
        String myRole,
        boolean plansOnly, boolean startReminder,
        boolean hasPlanBundle,
        List<TransferPlan> attachedPlans,
        String expiresAt,
        String createdAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String respondedAt) { }

    /**
     * 申请人只知道对方的一个登录标识：手机号或用户名。
     *
     * 手机号账号的用户名由系统生成，家属通常只记得手机号，所以两种都支持；
     * 显示名不唯一，永远不作为认人依据。
     */
    public record CreateCareRequestRequest(
        // 二选一，必填校验在服务层：@NotBlank 会让只填手机号的请求直接被 400 拦掉
        String targetUsername,
        String targetPhone,
        String relationType,
        /** 可选：附上一份自己代写的「被照护型」档案，审批通过后共用原档案 */
        String offeredProfileId,
        Boolean startReminder, List<String> planTokens,
        @jakarta.validation.constraints.Size(max = 200, message = "说明不能超过 200 字") String note) { }

    /**
     * 审批照护申请。
     *
     * allowPlanCreation 必须显式提交：缺省不授予「代为建立用药计划」，
     * 避免一个不带该字段的调用静默拿到写入权限。
     */
    public record ApproveCareRequestRequest(
        // 附带档案时不需要选：直接接收原档案，因此不能加 @NotBlank
        String profileId,
        Boolean allowPlanCreation, Boolean startReminder, List<String> confirmedPlanTokens,
        Boolean allowConfirmMedication) { }

    /**
     * 当前账号能否再发起新的照护申请（去照护别人）。
     *
     * 规则：正在被家人照护（被照护对象）且名下有用药计划正在执行时，
     * 这段时间内不能再去申请照护其他人；计划结束/暂停或照护关系解除后自动恢复。
     * allowed=false 时 code / reason 直接给页面展示。
     */
    public record CareEligibilityView(boolean allowed, String code, String reason) { }
}
