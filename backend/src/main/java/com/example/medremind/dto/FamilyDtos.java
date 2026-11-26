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
        String profileName) { }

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
}
