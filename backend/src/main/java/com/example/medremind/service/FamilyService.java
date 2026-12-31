package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.FamilyDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.FamilyRepository;
import com.example.medremind.repository.FamilyRepository.CareRequestRow;
import com.example.medremind.repository.FamilyRepository.InvitationRow;
import com.example.medremind.repository.FamilyRepository.RelationRow;
import com.example.medremind.repository.MedicationProfileRepository.ProfileRow;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    /** 允许接收的旧授权码 + 本次细化的结构化权限码（库表 CHECK 仅约束旧表） */
    private static final Set<String> PERMISSION_CODES = new LinkedHashSet<>() {{
        addAll(CarePermissionService.LEGACY_CODES);
        addAll(CarePermissionService.GRANULAR_CODES);
    }};

    /**
     * 接受邀请后默认授予的只读能力：能看档案、提醒与服药记录。
     * 只给"能看"：改提醒、代记服药、代录/删提醒都属于需要逐项单独授的动作，
     * 默认给出去等于把照护关系一次变成完全代理。服药记录同属只读，
     * 照护者监督家人服药是基础场景，故一并默认授予（仍可由被照护人关闭）。
     */
    private static final List<String> DEFAULT_CODES = List.of("VIEW_PROFILE", "VIEW_REMINDERS", "VIEW_MEDICATION_RECORDS");

    private static final List<String> RELATION_TYPES =
        List.of("PARENT", "CHILD", "SPOUSE", "RELATIVE", "CAREGIVER");

    /** 邀请有效期 7 天（mock 行为）。库表没有默认值，必须由服务端写入 */
    private static final int INVITATION_VALID_DAYS = 7;

    /** 照护申请同样 7 天：时间窗与邀请码一致，过期后必须由申请人重新发起 */
    private static final int CARE_REQUEST_VALID_DAYS = 7;

    private final AgeRegistrationService ages;
    private final CarePlanHandoff handoff;
    private final FamilyRepository family;
    private final MedicationProfileService profiles;
    private final AuditService audit;
    /** 邀请被接受/拒绝时通知发起人：他等的是一个结果，不该靠反复刷新家庭页去猜 */
    private final NotificationService notifications;
    /** 手机号只以 HMAC 查找列存在，按手机号找账号必须走它，不能明文比对 */
    private final CryptoService crypto;
    /** 已发送计划里的药名存在 plans_json；只读取展示字段，不在这里反序列化成完整 Candidate */
    private final ObjectMapper json;

    public FamilyService(FamilyRepository family, MedicationProfileService profiles, AuditService audit,
                         NotificationService notifications, CryptoService crypto, ObjectMapper json, CarePlanHandoff handoff, AgeRegistrationService ages) {
        this.ages = ages;
        this.handoff = handoff;
        this.family = family;
        this.profiles = profiles;
        this.audit = audit;
        this.notifications = notifications;
        this.crypto = crypto;
        this.json = json;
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
        for (RelationRow row : rows) {
            codes.put(row.id(), "ACTIVE".equals(row.status())
                ? profiles.activePermissionCodes(row.profileId(), row.relatedUserId()) : List.of());
        }

        return rows.stream()
            .map(row -> toRelation(row, codes.getOrDefault(row.id(), List.of()), user))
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

        // 历史邀请在接收时也要校验，不允许已发出的邀请码绕开未成年人保护。
        ages.checkInvitationOwner(invite.inviterId(),user.getId());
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

    /* ------------------------------ 照护申请（反方向） ------------------------------ */

    /**
     * 家属发起照护申请：申请人是家属，处置人是档案主人。
     *
     * 与 createInvitation 的分工要说清：
     * - 邀请是"档案主人主动把档案开放给某人"，发起时就知道共享哪一份档案；
     * - 申请是"家属主动提出要照顾某人"，此时他还看不到对方的档案列表，
     *   所以 profileId 留空，由档案主人在审批时选定——这也是照护申请单独建表的原因。
     *
     * 申请不要求任何人抄码：服务端生成一个内部处置标识随机串，仅用于消息链接定位这条申请，
     * 家属不必念给老人听，老人也不必去别处粘贴——点开消息就进审批。
     */
    @Transactional
    public FamilyDtos.CareRequestView createCareRequest(User user, FamilyDtos.CreateCareRequestRequest req) {
        String username = blankToNull(req == null ? null : req.targetUsername());
        String phone = blankToNull(req == null ? null : req.targetPhone());
        if (username == null && phone == null) {
            throw new BusinessException("INVALID_TARGET", "请填写对方的手机号或登录用户名", HttpStatus.BAD_REQUEST);
        }
        family.lockSender(user.getId());
        // 按发起人的账号年龄判定，其他档案的执行情况不影响本次资格。
        FamilyDtos.CareEligibilityView eligibility = careRequestEligibility(user);
        if (!eligibility.allowed()) {
            throw new BusinessException(eligibility.code(), eligibility.reason(), HttpStatus.CONFLICT);
        }
        FamilyRepository.UserBrief target = phone != null
            ? family.findActiveUserByPhoneHash(crypto.lookupHash(PhoneNumbers.normalize(phone)))
            : family.findActiveUserByUsername(username);
        if (target == null) {
            throw new BusinessException("TARGET_NOT_FOUND", "该账号不存在或不可用，请核对手机号或登录用户名",
                HttpStatus.NOT_FOUND);
        }
        if (user.getId().equals(target.id())) {
            throw new BusinessException("CARE_REQUEST_SELF", "不能向自己发起照护申请", HttpStatus.BAD_REQUEST);
        }

        String relation = blankToNull(req.relationType());
        if (relation == null) relation = "RELATIVE";
        if (!RELATION_TYPES.contains(relation)) {
            throw new BusinessException("INVALID_RELATION_TYPE", "关系类型不合法", HttpStatus.BAD_REQUEST);
        }

        String note = blankToNull(req.note());
        String offeredProfileId = blankToNull(req.offeredProfileId());
        // 附带档案必须是自己维护的被照护型档案：接收后双方共用档案，不能拿别人的档案送人情
        ProfileRow offered = offeredProfileId == null ? null : profiles.requireOfferedProfile(user, offeredProfileId);

        if (offered == null && req.planTokens() != null && !req.planTokens().isEmpty())
            throw new BusinessException("INVALID_PROFILE", "请先选择所附计划的照护档案", HttpStatus.BAD_REQUEST);
        String bundle = req.planTokens() == null || req.planTokens().isEmpty() ? null
            : handoff.select(user, offeredProfileId, req.planTokens());

        // 重复提交回到原来那条：申请人反复点"生成"不该刷出一串待处理申请
        CareRequestRow pending = family.findPendingCareRequest(user.getId(), target.id());
        if (pending != null) {
            if (pending.plansOnly() || (bundle != null && pending.startReminder() != Boolean.TRUE.equals(req.startReminder())) || !Objects.equals(bundle, pending.planBundle())
                || (pending.offeredProfileId() != null && !pending.offeredProfileId().equals(offeredProfileId))) {
                throw pendingConflict();
            }
            // 先发过一条没带档案的申请、再补上附件：更新那条待处理申请，不另刷一条
            if (offeredProfileId != null && pending.offeredProfileId() == null) {
                family.updatePendingOfferedProfile(pending.id(), offeredProfileId);
                return toCareRequest(family.findCareRequest(pending.id()), user);
            }
            return toCareRequest(pending, user);
        }

        String code = careRequestCode();
        LocalDateTime expiresAt = LocalDate.now().plusDays(CARE_REQUEST_VALID_DAYS).atTime(23, 59);
        String id = family.insertCareRequest(user.getId(), target.id(), relation, note, offeredProfileId, code, expiresAt);

        // 消息本身就是入口：点开直达审批，不再让家属把码念给老人、也不让老人去别处粘贴
        String body;
        if (offered == null) {
            body = "打开本消息，选择要共享的用药档案并同意即可授权，无需输入任何码（7 天内有效）。";
        } else {
            body = "打开本消息即可查看并同意：对方附上了代写的用药档案「" + offered.displayName()
                + "」，同意后共用该档案并授权对方查看档案与提醒（7 天内有效）。";
        }
        if (bundle != null) {
            family.attachPlans(id, bundle, null, Boolean.TRUE.equals(req.startReminder()));
            body += "另附 " + req.planTokens().size() + " 个计划，" + arrangement(req.startReminder());;
        }
        body = body + (note == null ? "" : "对方说明：" + note);
        notifications.notify(target.id(), "FAMILY", user.getDisplayName() + " 申请照护你", body,
            "/pages/family/family?code=" + code);

        Map<String, Object> detail = new HashMap<>();
        detail.put("targetUserId", target.id());
        detail.put("relationType", relation);
        detail.put("requestCode", code);
        detail.put("offeredProfileId", offeredProfileId == null ? "" : offeredProfileId);
        audit.record(user, "CARE_REQUEST_CREATE", "照护申请", id, "SUCCESS", detail);

        return toCareRequest(family.findCareRequest(id), user);
    }

    private String arrangement(Boolean start) {
        return Boolean.TRUE.equals(start) ? "确认后开启提醒。" : "暂不开启提醒。";
    }

    // 成年人的不同档案角色相互独立。
    @Transactional(readOnly = true)
    public FamilyDtos.CareEligibilityView careRequestEligibility(User user) {
        if (ages.age(user)<18) {
            return new FamilyDtos.CareEligibilityView(false, "ADULT_REQUIRED","请先核验本人年龄，未成年人不能发起照护他人的申请。");
        }
        return new FamilyDtos.CareEligibilityView(true, null, null);
    }

    private BusinessException pendingConflict() {
        return new BusinessException("CARE_REQUEST_PENDING", "已有待处理的申请，请先撤回或等待对方处理", HttpStatus.CONFLICT);
    }

    @Transactional(readOnly = true)
    public List<FamilyDtos.TransferPlan> transferable(User user, String profileId) {
        if (!profiles.isMaintainedDependent(user, profileId)) profiles.requirePermission(user, profileId, "ADD_OTC_REMINDER");
        else profiles.requireOfferedProfile(user, profileId);
        return handoff.choices(user, profileId);
    }

    /** 已接收档案的家庭只补发计划，复用原申请的双方身份和档案，不能重新授予权限。 */
    @Transactional
    public FamilyDtos.CareRequestView sendPlans(User user, String id, FamilyDtos.SendPlansRequest req) {
        family.lockSender(user.getId());
        CareRequestRow prior = requireCareRequest(id);
        if (!user.getId().equals(prior.requesterId()) || !"APPROVED".equals(prior.status())
            || prior.plansOnly() || prior.offeredProfileId() == null) {
            throw new BusinessException("PLAN_SHARE_FORBIDDEN", "请选择本人已获授权的照护档案", HttpStatus.FORBIDDEN);
        }
        handoff.requireAuthorized(prior);
        String bundle = handoff.select(user, prior.offeredProfileId(), req.planTokens());
        CareRequestRow pending = family.findPendingCareRequest(user.getId(), prior.targetUserId());
        if (pending != null) {
            if (pending.plansOnly() && prior.profileId().equals(pending.profileId())
                && pending.startReminder() == Boolean.TRUE.equals(req.startReminder()) && bundle.equals(pending.planBundle())) return toCareRequest(pending, user);
            throw pendingConflict();
        }
        String code = careRequestCode();
        String requestId = family.insertCareRequest(user.getId(), prior.targetUserId(), prior.relationType(),
            null, prior.offeredProfileId(), code, LocalDateTime.now().plusDays(CARE_REQUEST_VALID_DAYS));
        family.attachPlans(requestId, bundle, prior, Boolean.TRUE.equals(req.startReminder()));
        notifications.notify(prior.targetUserId(), "FAMILY", user.getDisplayName() + " 发来用药计划",
            "请核对 " + req.planTokens().size() + " 个用药计划，" + arrangement(req.startReminder()) + "7 天内有效。",
            "/pages/family/family?code=" + code);
        audit.record(user, "CARE_PLAN_SEND", "照护申请", requestId, "SUCCESS", Map.of("originalRequest", id));
        return toCareRequest(family.findCareRequest(requestId), user);
    }

    @Transactional(readOnly = true)
    public List<FamilyDtos.CareRequestView> careRequests(User user, String status) {
        return family.findCareRequests(user.getId(), blankToNull(status))
            .stream().map(row -> toCareRequest(row, user)).toList();
    }

    /**
     * 凭申请码查看：只有被申请（档案主人）本人能看。
     *
     * 不放开给码的持有者：码是发给档案主人的，若任何人都能凭码读到申请人信息，
     * 码一旦被转发就等于泄露了"谁在申请照护谁"。
     */
    @Transactional(readOnly = true)
    public FamilyDtos.CareRequestView careRequestByCode(User user, String code) {
        String normalized = blankToNull(code) == null ? null : code.trim().toUpperCase();
        CareRequestRow row = normalized == null ? null : family.findCareRequestByCode(normalized);
        if (row == null) {
            throw new BusinessException("CARE_REQUEST_NOT_FOUND", "照护申请码无效", HttpStatus.NOT_FOUND);
        }
        if (!user.getId().equals(row.targetUserId())) {
            throw new BusinessException("CARE_REQUEST_NOT_YOURS", "这条照护申请不是发给你的", HttpStatus.FORBIDDEN);
        }
        return toCareRequest(row, user);
    }

    /**
     * 审批通过：建关系 + 写授权，与本人在邀请里接受的动作完全同源。
     *
     * allowPlanCreation 决定是否额外授予 ADD_OTC_REMINDER（代为建立用药计划，处方药与非处方药均可）。
     * 只有显式勾选才给——这是写权限，不能因为字段缺省就默认放开。
     */
    @Transactional
    public FamilyDtos.CareRequestView approveCareRequest(User user, String requestId,
                                                         FamilyDtos.ApproveCareRequestRequest req) {
        family.lockRequest(requestId);
        CareRequestRow request = requireCareRequest(requestId);
        requireTarget(user, request);
        if ("APPROVED".equals(request.status())) return toCareRequest(request, user);
        requirePending(request);
        if (request.planBundle() != null && request.startReminder() != Boolean.TRUE.equals(req.startReminder()))
            throw new BusinessException("PLAN_CONFIRM_REQUIRED", "请核对提醒安排后重新确认", HttpStatus.CONFLICT);

        ages.checkCareSender(user,request.requesterId());
        handoff.requireActiveSender(request.requesterId());
        if (request.plansOnly()) {
            handoff.apply(user, request, request.profileId(), req.confirmedPlanTokens());
            if (family.markCareRequestResponded(requestId, "APPROVED", request.profileId(), request.relationId()) == 0)
                throw new BusinessException("CARE_REQUEST_HANDLED", "该计划已处理", HttpStatus.CONFLICT);
            notifications.notify(request.requesterId(), "FAMILY", "用药计划已接收",
                request.startReminder() ? "对方已确认开启提醒。" : "对方已接收计划，暂未开启提醒。", "/family");
            return toCareRequest(family.findCareRequest(requestId), user);
        }
        String profileId;
        String offeredProfileId = request.offeredProfileId();
        if (offeredProfileId != null) {
            profileId = profiles.receiveOfferedProfile(user, offeredProfileId,
                request.requesterId());
            handoff.prepare(profileId);
        } else {
            profileId = blankToNull(req == null ? null : req.profileId());
            if (profileId == null) {
                throw new BusinessException("INVALID_PROFILE", "请选择要共享的用药档案", HttpStatus.BAD_REQUEST);
            }
            // 先确认档案在用且可访问，再确认当前账号对它有管理权：
            // 授权只能由档案本人或主要联系人给出，被授权家属不能把档案再转授出去
            profiles.requireAccessible(user, profileId);
            requireProfileManager(user, profileId);
        }

        handoff.apply(user, request, profileId, req.confirmedPlanTokens());
        RelationRow existing = family.findRelationByProfileAndUser(profileId, request.requesterId());
        String relationId;
        if (existing != null) {
            family.reactivateRelation(existing.id(), request.relationType(), user.getId());
            relationId = existing.id();
        } else {
            relationId = family.insertRelation(profileId, request.requesterId(),
                request.relationType(), user.getId());
        }

        List<String> codes = new ArrayList<>(DEFAULT_CODES);
        boolean allowPlanCreation = Boolean.TRUE.equals(req.allowPlanCreation());
        if (allowPlanCreation) codes.add("ADD_OTC_REMINDER");
        if (Boolean.TRUE.equals(req.allowConfirmMedication())) codes.add("CONFIRM_MEDICATION");
        family.replaceAuthorizations(relationId, codes, user.getId());

        if (family.markCareRequestResponded(requestId, "APPROVED", profileId, relationId) == 0) {
            throw new BusinessException("CARE_REQUEST_HANDLED", "该申请已处理", HttpStatus.CONFLICT);
        }

        CareRequestRow approved = family.findCareRequest(requestId);
        String profileName = approved == null || approved.profileName() == null ? "用药档案" : approved.profileName();
        String approvedBody = offeredProfileId != null
            ? "「" + profileName + "」已由对方接收；对方已授权你查看这份档案与用药提醒。"
            : "「" + profileName + "」已授权给你，可在「家庭与照护」查看。";
        if (request.planBundle() != null) approvedBody += request.startReminder() ? "所附计划已开启提醒。" : "所附计划已接收，暂未开启提醒。";
        notifications.notify(request.requesterId(), "FAMILY", "照护申请已通过",
            approvedBody + (allowPlanCreation ? "你也可以为这位家人建立用药计划并直接发送。" : ""),
            "/family");

        Map<String, Object> detail = new HashMap<>();
        detail.put("profileId", profileId);
        detail.put("relationId", relationId);
        detail.put("authorizations", codes);
        detail.put("offeredProfileId", offeredProfileId == null ? "" : offeredProfileId);
        audit.record(user, "CARE_REQUEST_APPROVE", "照护申请", requestId, "SUCCESS", detail);

        return toCareRequest(approved, user);
    }

    @Transactional
    public FamilyDtos.CareRequestView rejectCareRequest(User user, String requestId) {
        family.lockRequest(requestId);
        CareRequestRow request = requireCareRequest(requestId);
        requireTarget(user, request);
        requirePending(request);

        if (family.markCareRequestResponded(requestId, "REJECTED", null, null) == 0) {
            throw new BusinessException("CARE_REQUEST_HANDLED", "该申请已处理", HttpStatus.CONFLICT);
        }
        String targetName = request.targetName() == null ? "对方" : request.targetName();
        notifications.notify(request.requesterId(), "FAMILY", request.plansOnly() ? "对方未接收计划" : "照护申请未通过",
            request.plansOnly() ? "原档案提醒保持不变。" : "「" + targetName + "」没有同意这次照护申请。", "/family");
        audit.record(user, "CARE_REQUEST_REJECT", "照护申请", requestId, "SUCCESS",
            Map.of("requesterId", request.requesterId()));

        return toCareRequest(family.findCareRequest(requestId), user);
    }

    /** 申请人撤回：与撤销邀请对称，只有发起人能收回自己那条 */
    @Transactional
    public FamilyDtos.CareRequestView revokeCareRequest(User user, String requestId) {
        family.lockRequest(requestId);
        CareRequestRow request = requireCareRequest(requestId);
        if (!user.getId().equals(request.requesterId())) {
            throw new BusinessException("CARE_REQUEST_NOT_YOURS", "只有申请人可以撤回这条照护申请",
                HttpStatus.FORBIDDEN);
        }
        requirePending(request);

        if (family.markCareRequestRevoked(requestId) == 0) {
            throw new BusinessException("CARE_REQUEST_HANDLED", "该申请已处理", HttpStatus.CONFLICT);
        }
        audit.record(user, "CARE_REQUEST_REVOKE", "照护申请", requestId, "SUCCESS",
            Map.of("targetUserId", request.targetUserId()));

        return toCareRequest(family.findCareRequest(requestId), user);
    }

    /* -------------------------------- 授权调整 ------------------------------- */

    @Transactional
    public FamilyDtos.RelationView planGrant(User user,String id,String code,boolean enabled) {
        if (!PERMISSION_CODES.contains(code))
            throw new BusinessException("INVALID_PERMISSION_CODE","权限项不匹配",HttpStatus.BAD_REQUEST);
        RelationRow relation = requireRelation(id);
        if (!family.lockActiveRelation(id)) {
            throw new BusinessException("RELATION_INACTIVE","授权关系已失效",HttpStatus.CONFLICT);
        }
        boolean caregiver = user.getId().equals(relation.relatedUserId());
        boolean manager = profiles.isOwnProfile(user, relation.profileId());
        if (!caregiver && !manager) {
            throw new BusinessException("FORBIDDEN","只有档案本人或该关系的照护人可以调整这项授权",HttpStatus.FORBIDDEN);
        }
        if (caregiver) {
            /*
             * 照护人不得自行授予或扩大权限：开启必须由被照护人（档案本人）在授权页操作。
             * 照护人可以主动关闭自己已有的权限（包括旧自授权留下的历史行，关闭时一并撤销）。
             */
            if (enabled) {
                throw new BusinessException("SELF_GRANT_FORBIDDEN",
                    "照护人不能自行授予或扩大自身权限，请由被照护人在「家庭与照护授权」中开启", HttpStatus.FORBIDDEN);
            }
            if ("EDIT_OWN_REMINDER".equals(code)) {
                family.setPlanGrant(id, code, false, user.getId());
                for (String expanded : CarePermissionService.LEGACY_EDIT_EXPANSION) {
                    family.setPermissionGrant(id, relation.relatedUserId(), expanded, false, user.getId());
                }
            } else if (CarePermissionService.GRANULAR_CODES.contains(code)) {
                family.setPermissionGrant(id, relation.relatedUserId(), code, false, user.getId());
            } else {
                family.setPlanGrant(id, code, false, user.getId());
            }
            audit.record(user,"PLAN_AUTHORIZATION","照护授权",id,"SUCCESS",Map.of("code",code,"enabled",false,"selfRevoke",true));
            return toRelation(relation, profiles.activePermissionCodes(relation.profileId(), relation.relatedUserId()), user);
        }

        if ("EDIT_OWN_REMINDER".equals(code)) {
            // 兼容历史入口：EDIT_OWN_REMINDER 展开为三项结构化权限，但不再作为实际判定码
            family.setPlanGrant(id, code, enabled, user.getId());
            for (String expanded : CarePermissionService.LEGACY_EDIT_EXPANSION) {
                family.setPermissionGrant(id, relation.relatedUserId(), expanded, enabled, user.getId());
            }
        } else if (CarePermissionService.GRANULAR_CODES.contains(code)) {
            family.setPermissionGrant(id, relation.relatedUserId(), code, enabled, user.getId());
        } else {
            family.setPlanGrant(id, code, enabled, user.getId());
        }
        audit.record(user,"PLAN_AUTHORIZATION","照护授权",id,"SUCCESS",Map.of("code",code,"enabled",enabled));
        return toRelation(relation, profiles.activePermissionCodes(relation.profileId(), relation.relatedUserId()), user);
    }

    /**
     * 照护人逐项允许/收回「被照护人自行修改某一项」的例外授权。
     *
     * 方向与 planGrant 相反：授权人是照护人，受益人是档案本人；只有处于该关系的照护人
     * 可以操作，且不能借此修改照护人自己的权限。每项独立落库，收回立即生效。
     */
    @Transactional
    public FamilyDtos.RelationView selfEditPermission(User user, String id, String code, boolean enabled) {
        if (!CarePermissionService.SELF_EDIT_CODES.contains(code)) {
            throw new BusinessException("INVALID_PERMISSION_CODE", "权限项不匹配", HttpStatus.BAD_REQUEST);
        }
        RelationRow relation = requireRelation(id);
        if (!user.getId().equals(relation.relatedUserId())) {
            throw new BusinessException("FORBIDDEN", "只有该关系的照护人可以设置档案本人的自修改授权",
                HttpStatus.FORBIDDEN);
        }
        if (!family.lockActiveRelation(id)) {
            throw new BusinessException("RELATION_INACTIVE", "授权关系已失效", HttpStatus.CONFLICT);
        }
        String ownerId = family.findProfileOwnerId(relation.profileId());
        if (ownerId == null) throw new BusinessException("RELATION_INACTIVE", "档案归属不存在", HttpStatus.CONFLICT);
        family.setPermissionGrant(id, ownerId, code, enabled, user.getId());
        audit.record(user, "SELF_EDIT_AUTHORIZATION", "照护授权", id, "SUCCESS",
            Map.of("code", code, "enabled", enabled));
        return toRelation(relation, profiles.activePermissionCodes(relation.profileId(), relation.relatedUserId()), user);
    }

    @Transactional
    public FamilyDtos.RelationView updateAuthorizations(User user, String relationId,
                                                       FamilyDtos.UpdateAuthorizationsRequest req) {
        RelationRow relation = requireRelation(relationId);
        requireProfileManager(user, relation.profileId());
        if (user.getId().equals(relation.relatedUserId())) {
            throw new BusinessException("SELF_GRANT_FORBIDDEN", "照护人不能自行调整或扩大自身权限", HttpStatus.FORBIDDEN);
        }
        if (!family.lockActiveRelation(relationId)) {
            throw new BusinessException("RELATION_INACTIVE", "授权关系已失效", HttpStatus.CONFLICT);
        }

        List<String> submitted = req == null || req.authorizations() == null
            ? List.of()
            : req.authorizations().stream().filter(Objects::nonNull).distinct().toList();

        List<String> invalid = submitted.stream().filter(code -> !PERMISSION_CODES.contains(code)).toList();
        if (!invalid.isEmpty()) {
            throw new BusinessException("INVALID_PERMISSION_CODE",
                "不支持的权限项：" + String.join("、", invalid), HttpStatus.BAD_REQUEST);
        }
        List<String> oldCodes = new ArrayList<>();
        List<String> granular = new ArrayList<>();
        for (String code : submitted) {
            if (CarePermissionService.LEGACY_CODES.contains(code)) oldCodes.add(code);
            if (CarePermissionService.GRANULAR_CODES.contains(code)) granular.add(code);
            if ("EDIT_OWN_REMINDER".equals(code)) {
                for (String expanded : CarePermissionService.LEGACY_EDIT_EXPANSION) {
                    if (!granular.contains(expanded)) granular.add(expanded);
                }
            }
        }
        family.replaceAuthorizations(relationId, oldCodes, user.getId());
        family.replacePermissionGrants(relationId, relation.relatedUserId(), granular, user.getId());
        audit.record(user, "FAMILY_AUTHORIZATION_UPDATE", "照护授权", relationId, "SUCCESS",
            Map.of("profileId", relation.profileId(), "relatedUserName", relation.relatedUserName(),
                "authorizations", submitted));

        return toRelation(family.findRelation(relationId),
            profiles.activePermissionCodes(relation.profileId(), relation.relatedUserId()), user);
    }

    /**
     * 解除照护关系。
     *
     * 补了两处：mock 在这里完全没有权限校验，任何登录用户按 id 就能解除任意关系；
     * 另外授权要一并作废（写 revoked_at），否则关系没了、权限还在，是最典型的越权残留。
     * 已经生成的提醒不做级联改动——撤销影响的是"之后还能做什么"，不是"已经发生过什么"。
     *
     * 另加一条：用药计划还在执行期间，双方都不得解除；停止计划是照护人专属动作，
     * 被照护人只能请照护人先停计划，照护人则可先停计划再解除。
     */
    @Transactional
    public FamilyDtos.RelationView revoke(User user, String relationId) {
        RelationRow relation = requireRelation(relationId);
        boolean caregiver = user.getId().equals(relation.relatedUserId());
        boolean owner = profiles.isOwnProfile(user, relation.profileId());
        if (!caregiver && !owner) {
            throw new BusinessException("FORBIDDEN", "你没有解除该照护关系的权限", HttpStatus.FORBIDDEN);
        }

        if (family.hasProfilePlanInExecution(relation.profileId())) {
            throw new BusinessException("PLAN_IN_EXECUTION",
                owner ? "请先联系照护人停止用药计划，再解除照护关系"
                      : "请先停止用药计划，再解除照护关系",
                HttpStatus.CONFLICT);
        }

        family.revokeRelation(relationId);
        family.revokeAllAuthorizations(relationId);
        audit.record(user, "FAMILY_RELATION_REVOKE", "家庭关系", relationId, "SUCCESS",
            Map.of("profileId", relation.profileId(), "relatedUserName", relation.relatedUserName()));

        return toRelation(family.findRelation(relationId), List.of(), user);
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

    private CareRequestRow requireCareRequest(String requestId) {
        CareRequestRow request = family.findCareRequest(requestId);
        if (request == null) {
            throw new BusinessException("CARE_REQUEST_NOT_FOUND", "该照护申请不存在", HttpStatus.NOT_FOUND);
        }
        return request;
    }

    /** 审批与拒绝只有被申请人能点：申请人是"提出方"，不是"处置方" */
    private void requireTarget(User user, CareRequestRow request) {
        if (!user.getId().equals(request.targetUserId())) {
            throw new BusinessException("CARE_REQUEST_NOT_YOURS", "这条照护申请不是发给你的", HttpStatus.FORBIDDEN);
        }
    }

    private void requirePending(CareRequestRow request) {
        if (!"PENDING".equals(request.status())) {
            throw new BusinessException("CARE_REQUEST_HANDLED", "该申请已处理", HttpStatus.CONFLICT);
        }
        LocalDateTime expiresAt = parse(request.expiresAt());
        if (expiresAt != null && LocalDateTime.now().isAfter(expiresAt)) {
            throw new BusinessException("CARE_REQUEST_EXPIRED", "该申请已过期，请让对方重新发起", HttpStatus.CONFLICT);
        }
    }

    /** 只有档案本人或主要联系人可以发起邀请、调整授权：被照护者不能把别人也拉进来 */
    private void requireProfileManager(User user, String profileId) {
        if (!profiles.isOwnProfile(user, profileId)) {
            throw new BusinessException("FORBIDDEN",
                "只有档案本人或主要联系人可以发起家庭邀请或调整授权", HttpStatus.FORBIDDEN);
        }
    }

    private FamilyDtos.RelationView toRelation(RelationRow row, List<String> codes, User user) {
        if (row == null) return null;
        // 关系行的 related_user 恒为照护人：同一行在照护人眼里是"我照护别人"，
        // 在被照护人眼里是"别人照护我"，两侧要展示的字段完全不同。
        String myRole = user.getId().equals(row.relatedUserId()) ? "CAREGIVER" : "CARED";
        /*
         * 已发送计划只对「照护人」有意义：被照护人看到的是照护人姓名与联系方式，
         * 没有"我发给谁"这层关系。最近 5 份足够覆盖家庭场景，也避免关系列表被历史数据撑大。
         */
        List<FamilyDtos.SentPlanView> sentPlans = "CAREGIVER".equals(myRole) && row.profileId() != null
            ? family.findSentPlans(user.getId(), row.profileId(), 5).stream().map(this::toSentPlan).toList()
            : List.of();
        List<String> selfEditPermissions = "ACTIVE".equals(row.status()) ? family.findSelfEditCodes(row.id()) : List.of();
        return new FamilyDtos.RelationView(row.id(), row.profileId(), row.relatedUserId(), row.relatedUserName(),
            row.relationType(), row.status(), row.confirmedAt(), codes, row.profileName(),
            myRole, row.relatedUserPhoneMasked(), row.profilePersonName(), row.profileType(),
            row.profileDependentRelation(), row.profileGender(), sentPlans, selfEditPermissions);
    }

    /** 把一份邀请行转成关系卡上的计划条目；只取药名与状态，不下发完整候选 */
    private FamilyDtos.SentPlanView toSentPlan(FamilyRepository.SentPlanRow row) {
        List<String> names = new ArrayList<>();
        int count = 0;
        try {
            List<Map<String, Object>> plans = json.readValue(row.plansJson(),
                new TypeReference<List<Map<String, Object>>>() { });
            count = plans == null ? 0 : plans.size();
            if (plans != null) {
                for (Map<String, Object> plan : plans) {
                    Object name = plan.get("medicineName");
                    if (name != null && !String.valueOf(name).isBlank()) names.add(String.valueOf(name));
                }
            }
        } catch (Exception ignored) {
            // 历史数据里的异常 JSON 不该让整张关系卡渲染失败，退回「N 个药品」即可
        }
        String status = row.closedStatus() != null ? row.closedStatus() : row.acceptedBy() != null ? "ACCEPTED"
            : (expired(row.expiresAt()) ? "EXPIRED" : "PENDING");
        return new FamilyDtos.SentPlanView(row.id(), names, count, row.createdAt(), status, row.startReminder());
    }

    private static boolean expired(String iso) {
        if (iso == null || iso.isBlank()) return false;
        try {
            return LocalDateTime.parse(iso).isBefore(LocalDateTime.now());
        } catch (Exception e) {
            return false;
        }
    }

    private FamilyDtos.InvitationView toInvitation(InvitationRow row, User user) {
        if (row == null) return null;
        return new FamilyDtos.InvitationView(row.id(), row.inviterName(), row.inviteeName(), row.profileId(),
            row.profileName(), row.proposedRelation(), row.invitationCode(), row.status(),
            identityOf(user, row),
            row.expiresAt(), row.createdAt(), row.acceptedAt());
    }

    /**
     * 我在一条照护申请里的身份：REQUESTER / TARGET。
     *
     * 与邀请里的 identityOf 同一思路：页面能显示的按钮必须来自服务端判定，
     * 不能让前端拿 requesterId 自己比对——那样两边的规则会各写一份。
     */
    private FamilyDtos.CareRequestView toCareRequest(CareRequestRow row, User user) {
        if (row == null) return null;
        String role = user.getId().equals(row.requesterId()) ? "REQUESTER"
            : (user.getId().equals(row.targetUserId()) ? "TARGET" : null);
        return new FamilyDtos.CareRequestView(row.id(), row.requesterId(), row.requesterName(),
            row.targetUserId(), row.targetName(), row.relationType(), row.note(), row.requestCode(),
            row.status(), row.profileId(), row.profileName(),
            row.offeredProfileId(), row.offeredProfileName(), row.relationId(), role,
            row.plansOnly(), row.planBundle() != null && row.startReminder(), row.planBundle() != null, handoff.preview(row),
            row.expiresAt(), row.createdAt(), row.respondedAt());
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

    /** 照护申请码用 CARE- 前缀：输入框里一眼能分清是"我要被授权"还是"我在授权别人" */
    private static String careRequestCode() {
        return "CARE-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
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
