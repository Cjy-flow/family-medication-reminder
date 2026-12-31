package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.MedicationProfileRepository;
import com.example.medremind.repository.ProfileMedicineRepository;
import com.example.medremind.repository.ProfileMedicineRepository.ProfileMedicineRow;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.MedicationProfileRepository.ProfileRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;
import java.util.regex.Pattern;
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
 *
 * 关于 MANAGE_EMERGENCY_CONTACT：mock 用的是 EDIT_PROFILE_INFO，但库表
 * care_authorizations.permission_code 的 CHECK 约束里没有这个取值（见 V1 迁移第 164 行），
 * 写不进去。这里以库表为准，取其中唯一与档案编辑相关的 MANAGE_EMERGENCY_CONTACT，
 * 并把可改范围限制在它真正对应的两个字段上，而不是照搬 mock 的 4 个字段。
 */
@Service
public class MedicationProfileService {

    private static final List<String> OWNER_EDITABLE =
        List.of("displayName", "personName", "birthDate", "medicalHistory", "allergyHistory",
            "emergencyContactName", "emergencyContactPhoneMasked",
            "gender", "heightCm", "weightKg", "dependentRelation");
    // 被授权家属仍只能改紧急联系人，性别/身高/家属关系不在此列
    private static final List<String> CONTACT_EDITABLE =
        List.of("emergencyContactName", "emergencyContactPhoneMasked");

    private static final Map<String, String> FIELD_LABELS = new LinkedHashMap<>() {{
        put("profileType", "档案类型");
        put("displayName", "档案名称");
        put("personName", "姓名");
        put("birthDate", "出生日期");
        put("medicalHistory", "病史");
        put("allergyHistory", "过敏史");
        put("emergencyContactName", "紧急联系人");
        put("emergencyContactPhoneMasked", "联系方式");
        put("gender", "性别");
        put("heightCm", "身高");
        put("weightKg", "体重");
        put("dependentRelation", "家属关系");
    }};

    private final MedicationProfileRepository profiles;
    private final ProfileMedicineRepository medicines;
    private final AuditService audit;
    private final UserRepository users;
    private final MedicationProfileDraftService drafts;
    private final CarePermissionService carePermissions;

    private final AgeRegistrationService ages;
    public MedicationProfileService(MedicationProfileRepository profiles, ProfileMedicineRepository medicines,
                                    AuditService audit, UserRepository users, MedicationProfileDraftService drafts,
                                    CarePermissionService carePermissions, AgeRegistrationService ages) {
        this.ages=ages;
        this.profiles = profiles;
        this.medicines = medicines;
        this.audit = audit;
        this.users = users;
        this.drafts = drafts;
        this.carePermissions = carePermissions;
    }

    /* --------------------------------- 查询 --------------------------------- */

    @Transactional(readOnly = true)
    public List<ProfileDtos.ProfileResponse> list(User user) {
        List<ProfileRow> rows = visible(user);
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
        return profiles.findAccessibleByUser(user.getId()).stream()
            .filter(row -> user.getId().equals(row.ownerUserId()) || permitsProcessing(row))
            .toList();
    }

    List<String> reminderProfileIds(User user) {
        return visible(user).stream().filter(row -> hasPermission(user.getId(), row, "VIEW_REMINDERS"))
            .map(ProfileRow::id).toList();
    }

    private List<ProfileRow> visible(User user) {
        var unique = new java.util.LinkedHashMap<String, ProfileRow>();
        accessible(user).forEach(row -> unique.putIfAbsent(row.id(), row));
        return List.copyOf(unique.values());
    }

    public boolean hasPermission(User user, String profileId, String permission) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) return false;
        return hasPermission(user.getId(), profile, permission);
    }

    /** 同 hasPermission，但以用户 id 判断（邀请接收流程校验授权人时复用，避免自行复制规则） */
    public boolean hasPermissionForUser(String userId, String profileId, String permission) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) return false;
        return hasPermission(userId, profile, permission);
    }

    public boolean isCareManaged(String profileId) {
        return carePermissions.isCareManaged(profileId);
    }

    public List<String> activePermissionCodes(String profileId, String userId) {
        return profiles.activePermissionCodes(profileId, userId);
    }

    private boolean permitsProcessing(ProfileRow profile) {
        if (profile.ownerUserId()==null) return true;
        User subject=users.findById(profile.ownerUserId()).orElse(null);
        if (subject==null) return true;
        int age=ages.age(subject);
        if (age<0 || age>=14) return true;
        String guardian=ages.guardianId(subject);
        return age>=8 && guardian!=null && carePermissions.isCaregiverForProfile(profile.id(),guardian);
    }

    private boolean hasPermission(String userId, ProfileRow profile, String permission) {
        if (permission == null) return false;
        if ((!userId.equals(profile.ownerUserId()) || CarePermissionService.isStructural(permission))
            && !permitsProcessing(profile)) return false;
        boolean own = userId.equals(profile.ownerUserId()) || userId.equals(profile.primaryContactUserId());
        if (own) {
            if (!CarePermissionService.isStructural(permission)) return true;
            if (!carePermissions.isCareManaged(profile.id())) return true;
            String ownerId = profile.ownerUserId() != null ? profile.ownerUserId() : profile.primaryContactUserId();
            return carePermissions.hasOwnerException(profile.id(), ownerId, permission);
        }
        return carePermissions.hasCaregiverPermission(profile.id(), userId, permission);
    }

    public void requirePermission(User user, String profileId, String permission) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
        if (hasPermission(user.getId(), profile, permission)) return;
        boolean own = isOwnProfile(user, profileId);
        boolean relatedCaregiver = carePermissions.isCaregiverForProfile(profileId, user.getId());
        if (CarePermissionService.isStructural(permission) && own) {
            throw new BusinessException("CARE_MANAGEMENT_RESTRICTED",
                "该档案处于照护管理中，请联系照护人授权后再修改", HttpStatus.FORBIDDEN);
        }
        throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
    }

    /**
     * 计划暂停/恢复/停止提醒等日常控制：被照护人本人始终保留；
     * 照护人需要取得「提醒设置」授权；读权限仍需具备。
     */
    /** 与 requireReminderControl 同一规则的非抛错版本，供列表/详情决定是否显示「停止提醒」入口 */
    public boolean canControlReminders(User user, String profileId) {
        if (!hasPermission(user, profileId, "VIEW_REMINDERS")) return false;
        if (isOwnProfile(user, profileId)) return true;
        return hasPermission(user, profileId, "MANAGE_REMINDER_SETTINGS");
    }

    public void requireReminderControl(User user, String profileId) {
        if (!hasPermission(user, profileId, "VIEW_REMINDERS")) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
        if (!isOwnProfile(user, profileId)) {
            requirePermission(user, profileId, "MANAGE_REMINDER_SETTINGS");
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

    public boolean isPersonalProfile(User user, String profileId) {
        return isPersonalProfile(user, profiles.findById(profileId));
    }

    private boolean isPersonalProfile(User user, ProfileRow profile) {
        return profile != null && "ACTIVE".equals(profile.status())
            && user.getId().equals(profile.ownerUserId());
    }

    public boolean isMaintainedDependent(User user, String profileId) {
        ProfileRow profile = profiles.findById(profileId);
        return profile != null && "ACTIVE".equals(profile.status()) && "DEPENDENT".equals(profile.profileType())
            && profile.ownerUserId() == null && user.getId().equals(profile.primaryContactUserId());
    }

    /* ------------------------- 家属代写档案的转交 ------------------------- */

    /**
     * 校验「申请照护时附带的档案」。
     *
     * 只允许附带由当前用户作为主要联系人维护的被照护型档案。
     */
    public ProfileRow requireOfferedProfile(User user, String profileId) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) {
            throw new BusinessException("OFFERED_PROFILE_NOT_FOUND", "要附带的用药档案不存在或已归档", HttpStatus.NOT_FOUND);
        }
        if (!isMaintainedDependent(user, profileId) || profiles.wasTransferred(profileId)) {
            throw new BusinessException("OFFERED_PROFILE_FORBIDDEN", "请选择自己维护且尚未交接的照护档案", HttpStatus.FORBIDDEN);
        }
        return profile;
    }

    @Transactional
    public String receiveOfferedProfile(User target, String id, String requesterId) {
        if (profiles.wasTransferred(id) || !profiles.claimDependent(id, requesterId, target.getId())) {
            throw new BusinessException("OFFERED_PROFILE_INVALID", "档案已交接或归属已变化，请刷新后核对", HttpStatus.CONFLICT);
        }
        audit.record(target, "PROFILE_RECEIVE_OFFERED", "用药档案", id, "SUCCESS", Map.of("requesterId", requesterId));
        return id;
    }

    /**
     * 该账号能否维护指定档案下的药品资料。
     *
     * 只有档案所有者或主要联系人可写；被授权家属只读（与"不把 id 是否存在变成可探测信息"一致，
     * 越权按 404 处理）。不复用 requireAccessible：那个方法允许授权家属访问，权限口径不同。
     * 不新增权限码，避免改 care_authorizations.permission_code 的 CHECK 约束。
     */
    public void requireManageMedicines(User user, String profileId) {
        requirePermission(user, profileId, "MANAGE_PROFILE_MEDICINES");
    }

    /* ------------------------------ 当前用药档案 ------------------------------ */

    @Transactional(readOnly = true)
    public String resolveCurrentProfileId(User user) {
        return accessible(user).stream().filter(row -> isPersonalProfile(user, row))
            .sorted(java.util.Comparator.comparingInt(row -> row.id().equals(user.getCurrentProfileId()) ? 0
                : "SELF".equals(row.profileType()) ? 1 : 2))
            .findFirst().map(ProfileRow::id).orElse(null);
    }

    /**
     * 切换当前用药档案。
     *
     * 必须在这里重新鉴权：前端明确不做权限推断（见 README「权限边界」），
     * 若只信任客户端传来的 id，等于把"换一个身份去看数据"的口子留给调用方。
     */
    @Transactional
    public ProfileDtos.SwitchProfileResponse switchCurrentProfile(User user, String profileId) {
        ProfileRow target = visible(user).stream()
            .filter(row -> row.id().equals(profileId))
            .findFirst()
            // 与 update 保持一致：不区分"不存在"与"无权限"，避免这个接口被用来探测档案是否存在
            .orElseThrow(() -> new BusinessException("PROFILE_NOT_FOUND",
                "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND));

        if (!isPersonalProfile(user, target)) {
            throw new BusinessException("PROFILE_NOT_PERSONAL", "照护档案不能设为本人档案，请在档案管理中查看",
                HttpStatus.FORBIDDEN);
        }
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
        // 一个账号只能有一份本人型档案：否则「当前档案」「计划归属」「统计口径」都会分叉。
        // 为家人/老人建档必须选被照护型，这条约束在更新接口里同样生效。
        if ("SELF".equals(profileType) && profiles.countActiveSelfProfiles(user.getId()) > 0) {
            throw new BusinessException("SELF_PROFILE_EXISTS", "你已有本人型档案；为家人建档请选择被照护型",
                HttpStatus.CONFLICT);
        }
        String personName = blankToNull(req.personName());
        if (personName == null) throw new BusinessException("INVALID_PERSON_NAME", "请填写姓名", HttpStatus.BAD_REQUEST);
        String displayName = personName + "的用药档案";
        String creationReason = req.creationReason().trim();

        // 家属关系：仅被照护型必填；本人型强制置 null，忽略前端误传
        String dependentRelation;
        if ("DEPENDENT".equals(profileType)) {
            dependentRelation = blankToNull(req.dependentRelation());
            if (dependentRelation == null) {
                throw new BusinessException("DEPENDENT_RELATION_REQUIRED", "请选择被照护家属关系", HttpStatus.BAD_REQUEST);
            }
        } else {
            dependentRelation = null;
        }
        String contactName = blankToNull(req.emergencyContactName());
        String contactPhone = blankToNull(req.emergencyContactPhoneMasked());
        if ("DEPENDENT".equals(profileType) && (contactName == null || contactPhone == null)) {
            throw new BusinessException("EMERGENCY_CONTACT_REQUIRED", "请填写紧急联系人姓名和手机号", HttpStatus.BAD_REQUEST);
        }
        if (contactPhone != null) contactPhone = PhoneNumbers.normalize(contactPhone);
        String birthDate = normalizeBirthDate(req.birthDate());
        BigDecimal height = normalizeMeasurement(req.heightCm(), "身高", "INVALID_HEIGHT");
        BigDecimal weight = normalizeMeasurement(req.weightKg(), "体重", "INVALID_WEIGHT");
        String draftId = blankToNull(req.draftId());
        if (draftId != null) drafts.lockForPromotion(user, draftId);

        String id = UUID.randomUUID().toString();
        // 只有"本人档案"才把所有权记在自己名下；被照护档案归属为空，靠主要联系人建立关联
        String ownerUserId = "SELF".equals(profileType) ? user.getId() : null;

        profiles.insert(id, ownerUserId, profileType, displayName, personName, birthDate,
            blankToNull(req.gender()), height, weight, dependentRelation,
            blankToNull(req.medicalHistory()), blankToNull(req.allergyHistory()),
            user.getId(), contactName, contactPhone,
            user.getId(), creationReason, null);

        if (draftId != null) drafts.removePromoted(user, draftId);
        audit.record(user, "PROFILE_CREATE", "用药档案", id, "SUCCESS",
            Map.of("displayName", displayName, "personName", personName,
                "profileType", profileType, "creationReason", creationReason));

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
        String targetType = blankToNull(req.profileType()) == null ? profile.profileType() : req.profileType();
        if (!targetType.equals(profile.profileType())) {
            throw new BusinessException("PROFILE_TYPE_IMMUTABLE", "档案创建后不能更改归属类型，请单独建立对应档案",
                HttpStatus.CONFLICT);
        }
        List<String> allowed = editableFields(profile, user);
        if (allowed.isEmpty()) {
            boolean own = isOwnProfile(user, profileId);
            boolean relatedCaregiver = carePermissions.isCaregiverForProfile(profileId, user.getId());
            if (own || relatedCaregiver) {
                throw new BusinessException("CARE_MANAGEMENT_RESTRICTED",
                    own ? "该档案处于照护管理中，请联系照护人授权后再修改"
                        : "该档案处于照护管理中，当前账号尚未取得修改授权",
                    HttpStatus.FORBIDDEN);
            }
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }

        Map<String, String> submitted = new LinkedHashMap<>();
        submitted.put("profileType", req.profileType());
        submitted.put("displayName", req.displayName());
        submitted.put("personName", req.personName());
        submitted.put("birthDate", req.birthDate());
        submitted.put("medicalHistory", req.medicalHistory());
        submitted.put("allergyHistory", req.allergyHistory());
        submitted.put("emergencyContactName", req.emergencyContactName());
        submitted.put("emergencyContactPhoneMasked", req.emergencyContactPhoneMasked());
        submitted.put("gender", req.gender());
        submitted.put("heightCm", req.heightCm());
        submitted.put("weightKg", req.weightKg());
        submitted.put("dependentRelation", req.dependentRelation());

        Map<String, String> current = new LinkedHashMap<>();
        current.put("profileType", profile.profileType());
        current.put("displayName", profile.displayName());
        current.put("personName", profile.personName());
        current.put("birthDate", profile.birthDate());
        current.put("medicalHistory", profile.medicalHistory());
        current.put("allergyHistory", profile.allergyHistory());
        current.put("emergencyContactName", profile.emergencyContactName());
        current.put("emergencyContactPhoneMasked", profile.emergencyContactPhoneMasked());
        current.put("gender", profile.gender());
        current.put("heightCm", formatMeasurement(profile.heightCm()));
        current.put("weightKg", formatMeasurement(profile.weightKg()));
        current.put("dependentRelation", profile.dependentRelation());

        // 请求中若夹带了未获授权的字段且值确实发生变化，明确拒绝而不是静默忽略，
        // 否则调用方会以为保存成功；未变化的字段不做限制，兼容旧页面整表提交。
        boolean ownProfile = isOwnProfile(user, profileId);
        for (String field : OWNER_EDITABLE) {
            if (allowed.contains(field)) continue;
            if ("dependentRelation".equals(field) && "SELF".equals(targetType)) continue;
            String raw = submitted.get(field);
            if (raw == null) continue;
            String value;
            if ("birthDate".equals(field)) {
                value = normalizeBirthDate(raw);
            } else if ("heightCm".equals(field)) {
                value = formatMeasurement(normalizeMeasurement(raw, "身高", "INVALID_HEIGHT"));
            } else if ("weightKg".equals(field)) {
                value = formatMeasurement(normalizeMeasurement(raw, "体重", "INVALID_WEIGHT"));
            } else if ("emergencyContactPhoneMasked".equals(field)) {
                value = blankToNull(raw);
                if (value != null && !value.equals(current.get(field))) value = PhoneNumbers.normalize(value);
            } else {
                value = blankToNull(raw);
            }
            if (java.util.Objects.equals(current.get(field), value)) continue;
            throw new BusinessException("CARE_MANAGEMENT_RESTRICTED",
                ownProfile ? "该档案处于照护管理中，请联系照护人授权后再修改"
                    : "该档案处于照护管理中，当前账号尚未取得该项修改授权", HttpStatus.FORBIDDEN);
        }

        List<String> changes = new ArrayList<>();
        Map<String, String> next = new LinkedHashMap<>(current);
        for (String field : allowed) {
            String raw = submitted.get(field);
            // 本人型恒无家属关系：即使请求没带 dependentRelation，也要把旧关系清空，
            // 否则 SELF 档案会残留一个"家属关系"，展示与导出都会自相矛盾。
            if ("dependentRelation".equals(field) && "SELF".equals(targetType)) {
                if (current.get(field) != null) {
                    next.put(field, null);
                    changes.add(FIELD_LABELS.get(field) + "：" + orUnset(current.get(field)) + " → 未填写");
                }
                continue;
            }
            if (raw == null) continue; // 未提交该字段表示本次不改
            String value;
            if ("birthDate".equals(field)) {
                value = normalizeBirthDate(raw);
            } else if ("heightCm".equals(field)) {
                value = formatMeasurement(normalizeMeasurement(raw, "身高", "INVALID_HEIGHT"));
            } else if ("weightKg".equals(field)) {
                value = formatMeasurement(normalizeMeasurement(raw, "体重", "INVALID_WEIGHT"));
            } else if ("emergencyContactPhoneMasked".equals(field)) {
                value = blankToNull(raw);
                if (value != null && !value.equals(current.get(field))) value = PhoneNumbers.normalize(value);
            } else {
                value = blankToNull(raw);
            }
            if ("displayName".equals(field) && value == null) {
                throw new BusinessException("INVALID_DISPLAY_NAME", "档案名称不能为空", HttpStatus.BAD_REQUEST);
            }
            // 姓名不允许清空：编辑时可以把旧档案缺的姓名补上，但不能把它删掉
            if ("personName".equals(field) && value == null) {
                throw new BusinessException("INVALID_PERSON_NAME", "姓名不能为空", HttpStatus.BAD_REQUEST);
            }
            // 被照护型不允许传空串清空家属关系（null 才是"不改"）
            if ("dependentRelation".equals(field) && raw.isBlank()) {
                throw new BusinessException("DEPENDENT_RELATION_REQUIRED", "请选择被照护家属关系", HttpStatus.BAD_REQUEST);
            }
            if (String.valueOf(current.get(field)).equals(String.valueOf(value))) continue;
            next.put(field, value);
            if ("emergencyContactPhoneMasked".equals(field)) {
                changes.add("紧急联系人手机号已更新");
            } else {
                changes.add(FIELD_LABELS.get(field) + "：" + orUnset(current.get(field)) + " → " + orUnset(value));
            }
        }

        if (changes.isEmpty()) {
            return toUpdateResponse(profile, user, false, List.of());
        }

        profiles.updateEditableFields(profileId, next.get("displayName"), next.get("personName"), next.get("birthDate"),
            next.get("gender"), decimal(next.get("heightCm")), decimal(next.get("weightKg")), next.get("dependentRelation"),
            next.get("medicalHistory"), next.get("allergyHistory"),
            next.get("emergencyContactName"), next.get("emergencyContactPhoneMasked"));

        audit.record(user, "PROFILE_UPDATE", "用药档案", profileId, "SUCCESS",
            Map.of("targetName", profile.displayName(), "changes", changes));

        return toUpdateResponse(profiles.findById(profileId), user, true, changes);
    }

    /* --------------------------------- 删除 --------------------------------- */

    /**
     * 删除档案（软删除）。只允许所有者或主要联系人操作：
     * 被授权家属即使能改紧急联系人，也不能让整份档案从患者账号里消失。
     *
     * 历史服药记录、计划与审计保留；档案状态置为 ARCHIVED 后，
     * 列表、提醒调度、AI 上下文都会按 ACTIVE 过滤，等同于用户视角的"删除"。
     */
    @Transactional
    public void delete(User user, String profileId) {
        ProfileRow profile = profiles.findById(profileId);
        if (profile == null || !"ACTIVE".equals(profile.status())) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
        boolean own = user.getId().equals(profile.ownerUserId()) || user.getId().equals(profile.primaryContactUserId());
        if (!own) {
            throw new BusinessException("PROFILE_NOT_FOUND", "该用药档案不存在或你没有访问权限", HttpStatus.NOT_FOUND);
        }
        if (!hasPermission(user, profileId, "EDIT_PROFILE_INFO")) {
            throw new BusinessException("CARE_MANAGEMENT_RESTRICTED",
                "该档案处于照护管理中，请联系照护人授权后再执行归档操作", HttpStatus.FORBIDDEN);
        }

        profiles.archive(profileId);

        // 删的正好是当前档案时，顺手把选择落到剩下的第一份；一份都不剩则置空。
        if (profileId.equals(user.getCurrentProfileId())) {
            users.updateCurrentProfile(user.getId(), resolveCurrentProfileId(user));
        }

        audit.record(user, "PROFILE_DELETE", "用药档案", profileId, "SUCCESS",
            Map.of("displayName", profile.displayName(), "profileType", profile.profileType()));
    }

    /* ------------------------------ 编辑权限范围 ------------------------------ */

    /** 当前账号对该档案可修改的字段；空列表表示不可修改。每类字段独立判断，不互相扩大 */
    public List<String> editableFields(ProfileRow profile, User user) {
        boolean basic = hasPermission(user, profile.id(), "EDIT_PROFILE_INFO");
        boolean contact = hasPermission(user, profile.id(), "MANAGE_EMERGENCY_CONTACT");
        if (!basic && !contact) return List.of();
        List<String> fields = new ArrayList<>();
        for (String field : OWNER_EDITABLE) {
            boolean isContact = CONTACT_EDITABLE.contains(field);
            if ((isContact && contact) || (!isContact && basic)) fields.add(field);
        }
        return List.copyOf(fields);
    }

    /* -------------------------------- 映射 -------------------------------- */

    private ProfileDtos.ProfileResponse toResponse(ProfileRow profile, User user) {
        boolean isOwner = user.getId().equals(profile.ownerUserId());
        // 主要联系人不是"被授权"：被照护型档案由他建立并维护，文案要能区分这两种身份
        boolean full = hasPermission(user, profile.id(), "VIEW_PROFILE");
        boolean contact = full || hasPermission(user, profile.id(), "MANAGE_EMERGENCY_CONTACT");
        // 本人档案不给授权码数组：本人天然拥有全部权限，返回一份"看起来像被授权"的清单只会误导前端
        List<String> authorizations = isOwner ? List.of()
            : profiles.activePermissionCodes(profile.id(), user.getId());
        String relationLabel = !isOwner ? "照护型" : "SELF".equals(profile.profileType()) ? "本人型" : "被照护型";
        List<String> editable = editableFields(profile, user);
        boolean careManaged = carePermissions.isCareManaged(profile.id());
        boolean ownManager = user.getId().equals(profile.ownerUserId()) || user.getId().equals(profile.primaryContactUserId());
        boolean contactEditable = editable.contains("emergencyContactName");
        boolean basicEditable = editable.contains("displayName");
        boolean careRestricted = careManaged && (ownManager ? !(basicEditable && contactEditable) : editable.isEmpty());
        String careNotice = null;
        if (careManaged && careRestricted) {
            careNotice = ownManager
                ? "该档案处于照护管理中，部分修改需先联系照护人授权；你仍可解除照护关系，日常服药记录不受影响。"
                : "该档案处于照护管理中，当前账号尚未取得该项修改授权。";
        }
        List<String> caregiverNames = careManaged ? carePermissions.activeCaregiverNames(profile.id()) : List.of();
        return new ProfileDtos.ProfileResponse(
            profile.id(), profile.profileType(), profile.displayName(), profile.personName(),
            full ? profile.birthDate() : null,
            full ? profile.gender() : null, full ? formatMeasurement(profile.heightCm()) : null, full ? formatMeasurement(profile.weightKg()) : null,
            profile.dependentRelation(),
            full ? profile.medicalHistory() : null, full ? profile.allergyHistory() : null,
            full ? profile.ownerUserId() : null, full ? profile.primaryContactUserId() : null,
            contact ? profile.emergencyContactName() : null, contact ? profile.emergencyContactPhoneMasked() : null,
            full ? profile.creationReason() : null, profile.status(),
            isOwner, relationLabel, editable, authorizations,
            careManaged, careRestricted, careNotice, caregiverNames,
            hasPermission(user.getId(), profile, "VIEW_REMINDERS"),
            hasPermission(user.getId(), profile, "ADD_OTC_REMINDER"));
    }

    private ProfileDtos.UpdateProfileResponse toUpdateResponse(ProfileRow profile, User user,
                                                               boolean changed, List<String> changes) {
        ProfileDtos.ProfileResponse base = toResponse(profile, user);
        return new ProfileDtos.UpdateProfileResponse(
            base.id(), base.profileType(), base.displayName(), base.personName(), base.birthDate(),
            base.gender(), base.heightCm(), base.weightKg(), base.dependentRelation(),
            base.medicalHistory(), base.allergyHistory(),
            base.ownerUserId(), base.primaryContactUserId(),
            base.emergencyContactName(), base.emergencyContactPhoneMasked(),
            base.creationReason(), base.status(),
            base.isOwner(), base.relationLabel(), base.editableFields(), base.authorizations(),
            changed, changes, base.careManaged(), base.careRestricted(), base.careNotice(), base.caregiverNames(),
            base.canViewReminders(), base.canAddPlan());
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String orUnset(String value) {
        return (value == null || value.isBlank()) ? "未填写" : value;
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static String formatMeasurement(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    private static BigDecimal normalizeMeasurement(String value, String label, String code) {
        String input = blankToNull(value);
        if (input == null) return null;
        if (input.matches("[0-9]+(?:\\.[0-9]{1,2})?") && input.length() <= 32) {
            BigDecimal number = new BigDecimal(input);
            if (number.signum() > 0 && number.compareTo(new BigDecimal("100000000")) < 0) {
                return number.setScale(2);
            }
        }
        throw new BusinessException(code, label + "须大于 0，最多两位小数且整数部分最多 8 位", HttpStatus.BAD_REQUEST);
    }

    private static final Pattern BIRTH_DATE = Pattern.compile("([0-9]{4})-([0-9]{1,2})-([0-9]{1,2})");

    private static String normalizeBirthDate(String value) {
        String trimmed = blankToNull(value);
        if (trimmed == null) return null;
        var parts = BIRTH_DATE.matcher(trimmed);
        if (parts.matches()) {
            try {
                int year = Integer.parseInt(parts.group(1));
                LocalDate date = LocalDate.of(year, Integer.parseInt(parts.group(2)), Integer.parseInt(parts.group(3)));
                if (year > 0 && !date.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai")))) return date.toString();
            } catch (java.time.DateTimeException ignored) { }
        }
        throw new BusinessException("INVALID_BIRTH_DATE", "请输入真实且不晚于今天的出生日期", HttpStatus.BAD_REQUEST);
    }
}
