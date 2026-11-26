package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.FamilyDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.FamilyRepository;
import com.example.medremind.repository.FamilyRepository.InvitationRow;
import com.example.medremind.repository.FamilyRepository.RelationRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 家庭关系、邀请与照护授权。
 *
 * 与 mock 的关系说明：字段与交互按其实现复刻，但**若干处明显缺失的校验在这里补上了**，
 * 每一处都在方法注释里标注，不做静默偏差。共同的判断是：
 * 涉及"谁能看谁的档案"的接口，客户端传来的 id 一律不足以作为依据。
 */
@Service
public class FamilyService {

    /** 与 care_authorizations.permission_code 的 CHECK 约束保持一致 */
    private static final Set<String> PERMISSION_CODES = Set.of(
        "VIEW_PROFILE", "VIEW_REMINDERS", "ADD_OTC_REMINDER", "EDIT_OWN_REMINDER",
        "DELETE_OWN_REMINDER", "CONFIRM_MEDICATION", "VIEW_MEDICATION_RECORDS", "MANAGE_EMERGENCY_CONTACT");

    /**
     * 接受邀请后默认授予的两项。
     * 只给"能看"：改提醒、确认服药、删提醒都属于需要逐项单独授的动作，
     * 默认给出去等于把照护关系一次变成完全代理。
     */
    private static final List<String> DEFAULT_CODES = List.of("VIEW_PROFILE", "VIEW_REMINDERS");

    private static final List<String> RELATION_TYPES =
        List.of("PARENT", "CHILD", "SPOUSE", "RELATIVE", "CAREGIVER");

    /** 邀请有效期 7 天（mock 行为）。库表没有默认值，必须由服务端写入 */
    private static final int INVITATION_VALID_DAYS = 7;

    private final FamilyRepository family;
    private final MedicationProfileService profiles;
    private final AuditService audit;
    /** 邀请被接受/拒绝时通知发起人：他等的是一个结果，不该靠反复刷新家庭页去猜 */
    private final NotificationService notifications;

    public FamilyService(FamilyRepository family, MedicationProfileService profiles, AuditService audit,
                         NotificationService notifications) {
        this.family = family;
        this.profiles = profiles;
        this.audit = audit;
        this.notifications = notifications;
    }

    /* --------------------------------- 关系 --------------------------------- */

    @Transactional(readOnly = true)
    public List<FamilyDtos.RelationView> relations(User user, String profileId) {
        List<String> visible = profiles.accessibleProfileIds(user);
        if (profileId != null && !profileId.isBlank()) {
            /*
             * 带 profileId 时**同样**要过可见性判定。
             * mock 在这一支上直接返回该档案的关系、跳过了可见性过滤，
             * 于是"换一个 id"就能看到别人的家庭关系——这是本次补齐时特意纠正的一处。
             */
            profiles.requireAccessible(user, profileId);
            visible = List.of(profileId);
        }
        List<RelationRow> rows = family.findRelations(visible);
        // 可查看医疗资料不等于可查看该档案所有家庭成员和他们的授权。
        rows = rows.stream().filter(row -> profiles.isOwnProfile(user, row.profileId())
            || user.getId().equals(row.relatedUserId())).toList();
        Map<String, List<String>> codes = new HashMap<>();
        family.findAuthorizationCodesOf(rows.stream().map(RelationRow::id).toList())
            .forEach(pair -> codes.computeIfAbsent(pair[0], key -> new ArrayList<>()).add(pair[1]));

        return rows.stream()
            .map(row -> toRelation(row, codes.getOrDefault(row.id(), List.of())))
            .toList();
    }

    /* --------------------------------- 邀请 --------------------------------- */

    @Transactional(readOnly = true)
    public List<FamilyDtos.InvitationView> invitations(User user, String status, String profileId) {
        return family.findInvitations(user.getId(), blankToNull(status), blankToNull(profileId))
            .stream().map(row -> toInvitation(row, user)).toList();
    }

    @Transactional
    public FamilyDtos.InvitationView createInvitation(User user, FamilyDtos.CreateInvitationRequest req) {
        profiles.requireAccessible(user, req.profileId());
        requireProfileManager(user, req.profileId());

        String relation = blankToNull(req.proposedRelation());
        if (relation == null) relation = "RELATIVE";
        if (!RELATION_TYPES.contains(relation)) {
            throw new BusinessException("INVALID_RELATION_TYPE", "关系类型不合法", HttpStatus.BAD_REQUEST);
        }
        /*
         * 被邀请人只记称呼：对方很可能还没有账号，逼邀请人先让对方注册是把流程倒过来。
         * 接受邀请时才会把 invitee_id 填成真实用户（见 respond）。
         */
        String inviteeName = blankToNull(req.inviteeName());
        if (inviteeName == null) inviteeName = "待接收方确认";

        LocalDateTime expiresAt = LocalDate.now().plusDays(INVITATION_VALID_DAYS).atTime(23, 59);
        String id = family.insertInvitation(user.getId(), req.profileId(), inviteeName, relation,
            invitationCode(), expiresAt);

        audit.record(user, "FAMILY_INVITATION_CREATE", "家庭邀请", id, "SUCCESS",
            Map.of("profileId", req.profileId(), "inviteeName", inviteeName, "relationType", relation));

        return toInvitation(family.findInvitation(id), user);
    }

    /**
     * 接受或拒绝邀请。
     *
     * 相比 mock 补了三处校验，它们对应三个真实可被利用的缺口：
     * - 过期不拦：库表有 expires_at 与 EXPIRED 状态，mock 完全不看，过期邀请照样能兑现；
     * - 身份不验：任何登录用户拿着邀请 id 就能接受任意邀请，等于照护授权可以自助领取；
     * - 重复关系：唯一键 uk_profile_related_user 会拒绝第二行，mock 直接 push 会在真库炸成 500。
     */
    @Transactional
    public FamilyDtos.InvitationView respond(User user, String invitationId, FamilyDtos.RespondInvitationRequest req) {
        InvitationRow invite = family.findInvitation(invitationId);
        if (invite == null) {
            throw new BusinessException("INVITATION_NOT_FOUND", "邀请不存在", HttpStatus.NOT_FOUND);
        }
        if (!"PENDING".equals(invite.status())) {
            throw new BusinessException("INVITATION_HANDLED", "该邀请已处理", HttpStatus.CONFLICT);
        }
        LocalDateTime expiresAt = parse(invite.expiresAt());
        if (expiresAt != null && LocalDateTime.now().isAfter(expiresAt)) {
            throw new BusinessException("INVITATION_EXPIRED", "该邀请已过期，请让档案本人重新发起", HttpStatus.CONFLICT);
        }
        boolean mine = "INVITEE".equals(identityOf(user, invite));
        if (!mine) {
            throw new BusinessException("INVITATION_NOT_YOURS", "这条邀请不是发给你的", HttpStatus.FORBIDDEN);
        }

        boolean rejected = "REJECTED".equalsIgnoreCase(String.valueOf(req == null ? null : req.decision()));
        if (rejected) {
            family.markInvitationResponded(invitationId, "REJECTED", user.getId());
            notifyInviter(invite, user, true);
            audit.record(user, "FAMILY_INVITATION_REJECT", "家庭邀请", invitationId, "SUCCESS",
                Map.of("profileId", invite.profileId()));
            return toInvitation(family.findInvitation(invitationId), user);
        }

        RelationRow existing = family.findRelationByProfileAndUser(invite.profileId(), user.getId());
        String relationId;
        if (existing != null) {
            // 唯一键决定不能有第二行：曾撤销过的关系要复活，而不是新建
            family.reactivateRelation(existing.id(), invite.proposedRelation(), invite.inviterId());
            relationId = existing.id();
        } else {
            relationId = family.insertRelation(invite.profileId(), user.getId(),
                invite.proposedRelation(), invite.inviterId());
        }
        // 授权方是邀请人（档案本人或主要联系人），不是接受者——被授权人不能自己给自己发权限
        family.replaceAuthorizations(relationId, DEFAULT_CODES, invite.inviterId());
        family.markInvitationResponded(invitationId, "ACCEPTED", user.getId());
        notifyInviter(invite, user, false);

        audit.record(user, "FAMILY_INVITATION_ACCEPT", "家庭邀请", invitationId, "SUCCESS",
            Map.of("profileId", invite.profileId(), "relationId", relationId, "authorizations", DEFAULT_CODES));

        return toInvitation(family.findInvitation(invitationId), user);
    }

    /**
     * 凭邀请码认领邀请：把 invitee_id 填成当前账号，状态保持 PENDING。
     *
     * 认领解决的是"这条邀请发给谁"——邀请时对方可能还没有账号，库里只有一个称呼，
     * 没有可比的 id。用称呼比显示名会让"名字撞上"变成领取凭证，所以凭证换成
     * 邀请人手上那个一次性的码。
     *
     * 认领**不等于同意**：认领之后这条邀请才出现在被邀请人的待处理列表里，
     * 由他点接受或拒绝。把"输码"直接当成"同意"，等于替他做了那个决定，
     * 也顺手删掉了"拒绝"这个本该有的选项。
     */
    @Transactional
    public FamilyDtos.InvitationView claimInvitation(User user, FamilyDtos.ClaimInvitationRequest req) {
        String code = req == null ? null : blankToNull(req.code());
        if (code == null) {
            throw new BusinessException("INVALID_INVITATION_CODE", "请输入邀请码", HttpStatus.BAD_REQUEST);
        }
        InvitationRow invite = family.findInvitationByCode(code.trim().toUpperCase());
        if (invite == null) {
            throw new BusinessException("INVITATION_NOT_FOUND", "邀请码无效", HttpStatus.NOT_FOUND);
        }
        if (!"PENDING".equals(invite.status())) {
            throw new BusinessException("INVITATION_HANDLED", "该邀请已处理", HttpStatus.CONFLICT);
        }
        LocalDateTime expiresAt = parse(invite.expiresAt());
        if (expiresAt != null && LocalDateTime.now().isAfter(expiresAt)) {
            throw new BusinessException("INVITATION_EXPIRED", "该邀请已过期，请让档案本人重新发起", HttpStatus.CONFLICT);
        }
        // 自己发给自己没有意义：认领后会在"家庭关系"里凭空多出一个自己
        if (user.getId().equals(invite.inviterId())) {
            throw new BusinessException("INVITATION_SELF_CLAIM", "不能认领自己发起的邀请", HttpStatus.BAD_REQUEST);
        }
        // 重复点/接口重试不该报错：已经在本人名下，直接当作认领成功
        if (user.getId().equals(invite.inviteeId())) {
            return toInvitation(invite, user);
        }
        if (family.claimInvitation(invite.id(), user.getId()) == 0) {
            // 改到 0 行只有两种可能：状态被并发改掉，或另一个人先认领了
            throw new BusinessException("INVITATION_CLAIMED", "该邀请已被其他账号认领", HttpStatus.CONFLICT);
        }

        Map<String, Object> detail = new HashMap<>();
        detail.put("profileId", invite.profileId());
        if (invite.inviterName() != null) {
            detail.put("inviterName", invite.inviterName());
        }
        audit.record(user, "FAMILY_INVITATION_CLAIM", "家庭邀请", invite.id(), "SUCCESS", detail);
        // 回读：invitee_id 已落库，这里的身份判定才是 INVITEE
        return toInvitation(family.findInvitation(invite.id()), user);
    }

    /**
     * 撤销一条自己发起的邀请。
     *
     * 邀请是"发起人提出、对方决定"的一件事：接不接受属于被邀请人，
     * 发起人手上有的只是"把邀请收回"。
     * 少了这个动作，邀请发错人之后会一直躺在待处理列表里等一个不会来的确认，
     * 而发起人除了换档案重来没有别的办法。
     *
     * 与 respond 严格对称：那边验"这条是不是发给你的"，这边验"这条是不是你发的"。
     * 少任何一边，邀请的处置权就会落到本不该有它的人手上。
     */
    @Transactional
    public FamilyDtos.InvitationView revokeInvitation(User user, String invitationId) {
        InvitationRow invite = family.findInvitation(invitationId);
        if (invite == null) {
            throw new BusinessException("INVITATION_NOT_FOUND", "邀请不存在", HttpStatus.NOT_FOUND);
        }
        if (!"PENDING".equals(invite.status())) {
            throw new BusinessException("INVITATION_HANDLED", "该邀请已处理，无法撤销", HttpStatus.CONFLICT);
        }
        if (!"INVITER".equals(identityOf(user, invite))) {
            throw new BusinessException("INVITATION_NOT_YOURS", "只有邀请人可以撤销这条邀请", HttpStatus.FORBIDDEN);
        }

        family.markInvitationRevoked(invitationId);

        Map<String, Object> detail = new HashMap<>();
        detail.put("profileId", invite.profileId());
        // inviteeName 可能为空（老数据），而 Map.of 不接受 null 值，所以逐个放
        if (invite.inviteeName() != null) {
            detail.put("inviteeName", invite.inviteeName());
        }
        audit.record(user, "FAMILY_INVITATION_REVOKE", "家庭邀请", invitationId, "SUCCESS", detail);

        return toInvitation(family.findInvitation(invitationId), user);
    }

    /* -------------------------------- 授权调整 ------------------------------- */

    @Transactional
    public FamilyDtos.RelationView updateAuthorizations(User user, String relationId,
                                                       FamilyDtos.UpdateAuthorizationsRequest req) {
        RelationRow relation = requireRelation(relationId);
        requireProfileManager(user, relation.profileId());

        List<String> codes = req == null || req.authorizations() == null
            ? List.of()
            : req.authorizations().stream().filter(Objects::nonNull).distinct().toList();

        List<String> invalid = codes.stream().filter(code -> !PERMISSION_CODES.contains(code)).toList();
        if (!invalid.isEmpty()) {
            /*
             * 前端选项里有一个 EDIT_PROFILE_INFO，而库表的 CHECK 不认它。
             * 在这里明确报出非法项，而不是让数据库抛 500：前者能直接指出是哪一项不合法，
             * 后者只会告诉调用方"服务器错误"，也顺带把"前端选项与权限表不一致"这件事暴露出来。
             */
            throw new BusinessException("INVALID_PERMISSION_CODE",
                "不支持的权限项：" + String.join("、", invalid), HttpStatus.BAD_REQUEST);
        }

        family.replaceAuthorizations(relationId, codes, user.getId());
        audit.record(user, "FAMILY_AUTHORIZATION_UPDATE", "照护授权", relationId, "SUCCESS",
            Map.of("profileId", relation.profileId(), "relatedUserName", relation.relatedUserName(),
                "authorizations", codes));

        return toRelation(family.findRelation(relationId), family.findAuthorizationCodes(relationId));
    }

    /**
     * 解除照护关系。
     *
     * 补了两处：mock 在这里完全没有权限校验，任何登录用户按 id 就能解除任意关系；
     * 另外授权要一并作废（写 revoked_at），否则关系没了、权限还在，是最典型的越权残留。
     * 已经生成的提醒不做级联改动——撤销影响的是"之后还能做什么"，不是"已经发生过什么"。
     */
    @Transactional
    public FamilyDtos.RelationView revoke(User user, String relationId) {
        RelationRow relation = requireRelation(relationId);
        boolean allowed = profiles.isOwnProfile(user, relation.profileId())
            || user.getId().equals(relation.relatedUserId());
        if (!allowed) {
            throw new BusinessException("FORBIDDEN", "你没有解除该照护关系的权限", HttpStatus.FORBIDDEN);
        }

        family.revokeRelation(relationId);
        family.revokeAllAuthorizations(relationId);
        audit.record(user, "FAMILY_RELATION_REVOKE", "家庭关系", relationId, "SUCCESS",
            Map.of("profileId", relation.profileId(), "relatedUserName", relation.relatedUserName()));

        return toRelation(family.findRelation(relationId), List.of());
    }

    /* --------------------------------- 工具 --------------------------------- */

    /**
     * 把处置结果告诉邀请人。
     *
     * 只通知发起人，不通知被邀请人：接受/拒绝是他自己刚做的动作，
     * 再推一条"你已接受"属于回音，除了让未读数变多没有别的作用。
     */
    private void notifyInviter(InvitationRow invite, User invitee, boolean rejected) {
        String profileName = invite.profileName() == null ? "家人" : invite.profileName();
        notifications.notify(invite.inviterId(), "FAMILY",
            rejected ? "家庭邀请被拒绝" : "家庭邀请已接受",
            invitee.getDisplayName() + (rejected ? " 拒绝了你" : " 接受了你")
                + "关于「" + profileName + "」的照护邀请。",
            "/family");
    }

    private RelationRow requireRelation(String relationId) {
        RelationRow relation = family.findRelation(relationId);
        if (relation == null) {
            throw new BusinessException("RELATION_NOT_FOUND", "该家庭关系不存在", HttpStatus.NOT_FOUND);
        }
        return relation;
    }

    /** 只有档案本人或主要联系人可以发起邀请、调整授权：被照护者不能把别人也拉进来 */
    private void requireProfileManager(User user, String profileId) {
        if (!profiles.isOwnProfile(user, profileId)) {
            throw new BusinessException("FORBIDDEN",
                "只有档案本人或主要联系人可以发起家庭邀请或调整授权", HttpStatus.FORBIDDEN);
        }
    }

    private FamilyDtos.RelationView toRelation(RelationRow row, List<String> codes) {
        if (row == null) return null;
        return new FamilyDtos.RelationView(row.id(), row.profileId(), row.relatedUserId(), row.relatedUserName(),
            row.relationType(), row.status(), row.confirmedAt(), codes, row.profileName());
    }

    private FamilyDtos.InvitationView toInvitation(InvitationRow row, User user) {
        if (row == null) return null;
        return new FamilyDtos.InvitationView(row.id(), row.inviterName(), row.inviteeName(), row.profileId(),
            row.profileName(), row.proposedRelation(), row.invitationCode(), row.status(),
            identityOf(user, row),
            row.expiresAt(), row.createdAt(), row.acceptedAt());
    }

    /**
     * 我在一条邀请里的身份：INVITER / INVITEE / null。
     *
     * 只有一份规则（respond 的准入、revoke 的准入、对外返回的 myRole 都调它）。
     *
     * 两边都只看账号 id，不再有"称呼等于显示名也算"这条分支：
     * 显示名不是唯一键，拿它认人意味着谁把名字改成邀请人填的称呼，谁就能领走别人的邀请。
     * invitee_id 为空的那段时间，这条邀请不属于任何人——它只认码（见 claim）。
     */
    private static String identityOf(User user, InvitationRow invite) {
        if (user.getId().equals(invite.inviterId())) {
            return "INVITER";
        }
        return user.getId().equals(invite.inviteeId()) ? "INVITEE" : null;
    }

    /** 邀请码：给人念得出、也猜不到。用随机 UUID 前 8 位而不是序号 */
    private static String invitationCode() {
        return "FAM-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static LocalDateTime parse(String iso) {
        try {
            return iso == null ? null : LocalDateTime.parse(iso);
        } catch (Exception ignored) {
            return null;
        }
    }
}
