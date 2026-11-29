package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.MedicationProfileRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.MedicationProfileRepository.ProfileRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 用药档案业务。
 *
 * 权限模型（与 mock 的 profileEditScope 对齐，但有一处按库表约束修正）：
 * - 账号本人（owner_user_id）或主要联系人（primary_contact_user_id）：4 个字段都可改；
 * - 有效家庭关系 + MANAGE_EMERGENCY_CONTACT 授权：只能改紧急联系人与联系方式；
 * - 负责医生（资质通过 + 医患关系有效）：只能改出生日期（问诊获得的信息）；
 *
 * 关于 MANAGE_EMERGENCY_CONTACT：mock 用的是 EDIT_PROFILE_INFO，但库表
 * care_authorizations.permission_code 的 CHECK 约束里没有这个取值（见 V1 迁移第 164 行），
 * 写不进去。这里以库表为准，取其中唯一与档案编辑相关的 MANAGE_EMERGENCY_CONTACT，
 * 并把可改范围限制在它真正对应的两个字段上，而不是照搬 mock 的 4 个字段。
 */
@Service
public class MedicationProfileService {

    private static final List<String> OWNER_EDITABLE =
        List.of("displayName", "birthDate", "medicalHistory", "allergyHistory",
            "emergencyContactName", "emergencyContactPhoneMasked");
    private static final List<String> CONTACT_EDITABLE =
        List.of("emergencyContactName", "emergencyContactPhoneMasked");
    private static final List<String> DOCTOR_EDITABLE = List.of("birthDate");

    private static final Map<String, String> FIELD_LABELS = new LinkedHashMap<>() {{
        put("displayName", "档案名称");
        put("birthDate", "出生日期");
        put("medicalHistory", "病史");
        put("allergyHistory", "过敏史");
        put("emergencyContactName", "紧急联系人");
        put("emergencyContactPhoneMasked", "联系方式");
    }};

    private final MedicationProfileRepository profiles;
    private final AuditService audit;
    private final UserRepository users;

    public MedicationProfileService(MedicationProfileRepository profiles, AuditService audit, UserRepository users) {
        this.profiles = profiles;
        this.audit = audit;
        this.users = users;
    }

    /* --------------------------------- 查询 --------------------------------- */

    @Transactional(readOnly = true)
    public List<ProfileDtos.ProfileResponse> list(User user) {
        List<ProfileRow> rows = accessible(user);
        List<ProfileDtos.ProfileResponse> result = new ArrayList<>(rows.size());
        for (ProfileRow row : rows) {
            result.add(toResponse(row, user));
        }
        return result;
    }

    /**
     * 当前账号可访问的档案。
     *
     * 刻意不做 mock 里那个"没有任何档案就自动补一个本人档案"的兜底：
     * 那是演示数据为了不让页面空白加的方便做法。真实后端返回空列表才是诚实的——
     * 前端会据此提示用户先创建档案，而不是凭空出现一个他没建过的档案。
     */
    private List<ProfileRow> accessible(User user) {
        // 管理员身份不自动获得个人医疗数据；管理操作走专用管理接口。
        Map<String, ProfileRow> result = new LinkedHashMap<>();
        profiles.findAccessibleByUser(user.getId()).forEach(row -> result.put(row.id(), row));
        profiles.findAccessibleByDoctor(user.getId()).forEach(row -> result.put(row.id(), row));
        return new ArrayList<>(result.values());
    }

    public boolean hasPermission(User user, String profileId, String permission) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) return false;
        if (isOwnProfile(user, profileId)) return true;
        if (List.of("VIEW_PROFILE", "VIEW_REMINDERS", "VIEW_MEDICATION_RECORDS").contains(permission)
            && profiles.isResponsibleDoctor(profileId, user.getId())) return true;
        return profiles.activePermissionCodes(profileId, user.getId()).contains(permission);
    }

    public void requirePermission(User user, String profileId, String permission) {
        if (!hasPermission(user, profileId, permission)) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
    }

    /**
     * 该账号能否访问指定档案；不能访问时按"不存在"处理（404）。
     *
     * 提醒、服药记录、日历等模块一律调用这一处，而不是各自再写一份可访问规则：
     * 规则一旦有两份实现，迟早会漂开，而漂开的方向通常是"某个接口少校验一次"——
     * 表现是能读到别人的档案数据，且不报任何错。
     * 不区分"不存在"与"无权限"是为了不把"这个 id 是否存在"变成可探测的信息。
     */
    public void requireAccessible(User user, String profileId) {
        boolean accessible = accessible(user).stream().anyMatch(row -> row.id().equals(profileId));
        if (!accessible) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
    }

    /**
     * 该账号当前可访问的全部档案 id。
     *
     * 给"我需要一次看到所有可访问档案的关联数据"这类场景用（例如家庭关系列表）：
     * 逐个调用 requireAccessible 会变成 N 次查询，而把可访问规则抄一份到调用方更是绝对不该做的。
     */
    public List<String> accessibleProfileIds(User user) {
        return accessible(user).stream().map(ProfileRow::id).toList();
    }

    /**
     * 该档案是否属于本人（所有者或主要联系人）。
     *
     * 与 requireAccessible 是两件事，不能互相替代：
     * - requireAccessible 回答"能不能看"（含被授权照护的档案）
     * - 这个方法回答"是不是他自己的档案"，用于判断创建提醒后记 SELF_OTC 还是 GUARDIAN_OTC
     * 把两者混用会出现"给自己档案建的提醒被记成监护人代建"这类归属错误。
     */
    public boolean isOwnProfile(User user, String profileId) {
        ProfileRow profile = profiles.findById(profileId);
        return profile != null
            && (user.getId().equals(profile.ownerUserId()) || user.getId().equals(profile.primaryContactUserId()));
    }

    /* ------------------------------ 当前用药档案 ------------------------------ */

    /**
     * 解析账号当前的用药档案 id，供登录响应与 /me 使用。
     *
     * 每次读取都重新校验是否仍在可访问范围内，而不是直接返回库里存的那个 id：
     * 照护授权被撤销、档案被归档之后，存下来的 id 会变成一个"看不见却仍指向它"的悬空选择。
     * 前端拿它去拉提醒只会得到一片空白——用户看到的是"数据不见了"而不是"权限变了"，
     * 排查方向会被彻底带偏。失效时回退到第一条可访问档案；一条都没有则返回 null。
     */
    @Transactional(readOnly = true)
    public String resolveCurrentProfileId(User user) {
        List<ProfileRow> rows = accessible(user);
        if (rows.isEmpty()) return null;
        String stored = user.getCurrentProfileId();
        boolean stillAccessible = stored != null && rows.stream().anyMatch(row -> stored.equals(row.id()));
        return stillAccessible ? stored : rows.get(0).id();
    }

    /**
     * 切换当前用药档案。
     *
     * 必须在这里重新鉴权：前端明确不做权限推断（见 README「权限边界」），
     * 若只信任客户端传来的 id，等于把"换一个身份去看数据"的口子留给调用方。
     */
    @Transactional
    public ProfileDtos.SwitchProfileResponse switchCurrentProfile(User user, String profileId) {
        ProfileRow target = accessible(user).stream()
            .filter(row -> row.id().equals(profileId))
            .findFirst()
            // 与 update 保持一致：不区分"不存在"与"无权限"，避免这个接口被用来探测档案是否存在
            .orElseThrow(() -> new BusinessException("PROFILE_NOT_FOUND",
                "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND));

        users.updateCurrentProfile(user.getId(), target.id());

        // 切换会改变之后所有操作的归属对象，处于权限边界上，必须留痕
        audit.record(user, "PROFILE_SWITCH", "用药档案", target.id(), "SUCCESS",
            Map.of("targetName", target.displayName(), "profileType", target.profileType()));

        return new ProfileDtos.SwitchProfileResponse(target.id(), target.profileType(), target.displayName());
    }

    /* --------------------------------- 新建 --------------------------------- */

    @Transactional
    public ProfileDtos.ProfileResponse create(User user, ProfileDtos.CreateProfileRequest req) {
        String profileType = (req.profileType() == null || req.profileType().isBlank()) ? "SELF" : req.profileType();
        String displayName = req.displayName().trim();
        String creationReason = req.creationReason().trim();

        String id = UUID.randomUUID().toString();
        // 只有"本人档案"才把所有权记在自己名下；被照护档案归属为空，靠主要联系人建立关联
        String ownerUserId = "SELF".equals(profileType) ? user.getId() : null;

        profiles.insert(id, ownerUserId, profileType, displayName, normalizeBirthDate(req.birthDate()),
            blankToNull(req.medicalHistory()), blankToNull(req.allergyHistory()),
            user.getId(), blankToNull(req.emergencyContactName()), blankToNull(req.emergencyContactPhoneMasked()),
            user.getId(), creationReason);

        audit.record(user, "PROFILE_CREATE", "用药档案", id, "SUCCESS",
            Map.of("displayName", displayName, "profileType", profileType, "creationReason", creationReason));

        return toResponse(profiles.findById(id), user);
    }

    /* --------------------------------- 修改 --------------------------------- */

    /**
     * 逐字段比对，只更新真正变化的字段，并把「哪一项从什么改成什么」写入审计。
     * 全部字段都没变时返回 changed=false 且不写审计——避免审计里堆满"点了保存但什么都没改"的记录。
     */
    @Transactional
    public ProfileDtos.UpdateProfileResponse update(User user, String profileId, ProfileDtos.UpdateProfileRequest req) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) {
            // 与 ai 模块一致：不区分"不存在"与"无权限"，避免泄露档案是否存在
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
        List<String> allowed = editableFields(profile, user);
        if (allowed.isEmpty()) {
            /*
             * 与"档案不存在"返回同一个 404，而不是 403。
             *
             * 403 等于回答了一句"这个 id 确实存在，只是你没权限"——那本身就是可被利用的信息，
             * 用它可以逐个 id 试探哪些档案真实存在。接口对外只需要表达"改不了"这一种结果。
             * 提醒模块的 requireAccessible 用的是同一口径，两个模块必须一致，
             * 否则同一个问题在不同接口给出不同答案，反而更暴露。
             */
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }

        Map<String, String> submitted = new LinkedHashMap<>();
        submitted.put("displayName", req.displayName());
        submitted.put("birthDate", req.birthDate());
        submitted.put("medicalHistory", req.medicalHistory());
        submitted.put("allergyHistory", req.allergyHistory());
        submitted.put("emergencyContactName", req.emergencyContactName());
        submitted.put("emergencyContactPhoneMasked", req.emergencyContactPhoneMasked());

        Map<String, String> current = new LinkedHashMap<>();
        current.put("displayName", profile.displayName());
        current.put("birthDate", profile.birthDate());
        current.put("medicalHistory", profile.medicalHistory());
        current.put("allergyHistory", profile.allergyHistory());
        current.put("emergencyContactName", profile.emergencyContactName());
        current.put("emergencyContactPhoneMasked", profile.emergencyContactPhoneMasked());

        List<String> changes = new ArrayList<>();
        Map<String, String> next = new LinkedHashMap<>(current);
        for (String field : allowed) {
            String raw = submitted.get(field);
            if (raw == null) continue; // 未提交该字段表示本次不改
            String value = "birthDate".equals(field) ? normalizeBirthDate(raw) : blankToNull(raw);
            if ("displayName".equals(field) && value == null) {
                throw new BusinessException("INVALID_DISPLAY_NAME", "档案名称不能为空", HttpStatus.BAD_REQUEST);
            }
            if (String.valueOf(current.get(field)).equals(String.valueOf(value))) continue;
            next.put(field, value);
            changes.add(FIELD_LABELS.get(field) + "：" + orUnset(current.get(field)) + " → " + orUnset(value));
        }

        if (changes.isEmpty()) {
            return toUpdateResponse(profile, user, false, List.of());
        }

        profiles.updateEditableFields(profileId, next.get("displayName"), next.get("birthDate"),
            next.get("medicalHistory"), next.get("allergyHistory"),
            next.get("emergencyContactName"), next.get("emergencyContactPhoneMasked"));

        audit.record(user, "PROFILE_UPDATE", "用药档案", profileId, "SUCCESS",
            Map.of("targetName", profile.displayName(), "changes", changes));

        return toUpdateResponse(profiles.findById(profileId), user, true, changes);
    }

    /* ------------------------------ 编辑权限范围 ------------------------------ */

    /** 当前账号对该档案可修改的字段；空列表表示不可修改 */
    public List<String> editableFields(ProfileRow profile, User user) {
        if (user.getId().equals(profile.ownerUserId()) || user.getId().equals(profile.primaryContactUserId())) {
            return OWNER_EDITABLE;
        }
        if (profiles.activePermissionCodes(profile.id(), user.getId()).contains("MANAGE_EMERGENCY_CONTACT")) {
            return CONTACT_EDITABLE;
        }
        if (profiles.isResponsibleDoctor(profile.id(), user.getId())) {
            return DOCTOR_EDITABLE;
        }
        return List.of();
    }

    /* -------------------------------- 映射 -------------------------------- */

    private ProfileDtos.ProfileResponse toResponse(ProfileRow profile, User user) {
        boolean isOwner = user.getId().equals(profile.ownerUserId());
        boolean full = hasPermission(user, profile.id(), "VIEW_PROFILE");
        boolean contact = full || hasPermission(user, profile.id(), "MANAGE_EMERGENCY_CONTACT");
        return new ProfileDtos.ProfileResponse(
            profile.id(), profile.profileType(), profile.displayName(), full ? profile.birthDate() : null,
            full ? profile.medicalHistory() : null, full ? profile.allergyHistory() : null,
            full ? profile.ownerUserId() : null, full ? profile.primaryContactUserId() : null,
            contact ? profile.emergencyContactName() : null, contact ? profile.emergencyContactPhoneMasked() : null,
            full ? profile.creationReason() : null, profile.status(),
            isOwner, isOwner ? "本人档案" : "被授权档案", editableFields(profile, user));
    }

    private ProfileDtos.UpdateProfileResponse toUpdateResponse(ProfileRow profile, User user,
                                                               boolean changed, List<String> changes) {
        ProfileDtos.ProfileResponse base = toResponse(profile, user);
        return new ProfileDtos.UpdateProfileResponse(
            base.id(), base.profileType(), base.displayName(), base.birthDate(),
            base.medicalHistory(), base.allergyHistory(),
            base.ownerUserId(), base.primaryContactUserId(),
            base.emergencyContactName(), base.emergencyContactPhoneMasked(),
            base.creationReason(), base.status(),
            base.isOwner(), base.relationLabel(), base.editableFields(),
            changed, changes);
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String orUnset(String value) {
        return (value == null || value.isBlank()) ? "未填写" : value;
    }

    /**
     * 出生日期：入库前校验并归一化。
     * 不校验的话脏值会直接撞 DATE 列，结果是从"400 参数错误"变成"500 服务器错误"，误导排查方向。
     */
    private static String normalizeBirthDate(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) return null;
        try {
            return LocalDate.parse(trimmed).toString();
        } catch (Exception e) {
            throw new BusinessException("INVALID_BIRTH_DATE", "出生日期格式应为 YYYY-MM-DD", HttpStatus.BAD_REQUEST);
        }
    }
}
