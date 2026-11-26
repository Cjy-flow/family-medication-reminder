package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.DoctorDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.DoctorRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 普通用户提交医生认证，管理员审核后授予医生权限；每次申请只绑定一家机构。 */
@Service
public class DoctorService {

    private static final String ROLE_DOCTOR = "DOCTOR";

    /** 身份白名单：仅允许医生角色，其余一律 400，避免脏值落库 */
    private static final Set<String> APPLY_ROLES = Set.of(ROLE_DOCTOR);

    /** 这两个状态意味着"这份申请还没有结束"，因此不能换身份 */
    private static final Set<String> OPEN_STATUSES = Set.of("PENDING", "APPROVED");

    private static final Map<String, String> ROLE_LABELS = Map.of(ROLE_DOCTOR, "医生用户");

    private static final DoctorDtos.ProfileResponse EMPTY = new DoctorDtos.ProfileResponse(
        "NOT_SUBMITTED", ROLE_DOCTOR, "", "", "", null, null, null, null, List.of());

    private final DoctorRepository repository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public DoctorService(DoctorRepository repository, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public DoctorDtos.ProfileResponse profile(User user) {
        return repository.findProfile(user.getId()).map(this::toResponse).orElse(EMPTY);
    }

    @Transactional
    public DoctorDtos.ProfileResponse apply(User user, DoctorDtos.ApplyRequest request) {
        String applyRole = normalizeApplyRole(request.applyRole());
        if (request.proofFileId() != null && !request.proofFileId().isBlank()) {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM plan_imports WHERE id=? AND owner_id=? AND purpose='CREDENTIAL'", Integer.class, request.proofFileId(), user.getId());
            if (count == null || count != 1) throw new BusinessException("INVALID_PROOF", "认证材料不存在或不属于本人", HttpStatus.BAD_REQUEST);
        }

        // 机构必须真实存在：绑定表有外键，随便传一个名字进来不该等到写库才报错
        String institutionId = repository.findInstitutionIdByName(request.institutionName().trim())
            .orElseThrow(() -> new BusinessException("INSTITUTION_NOT_FOUND",
                "所选执业机构不存在或已停用，请重新选择", HttpStatus.BAD_REQUEST));
        if (request.institutionId() != null && !request.institutionId().isBlank()) {
            var selected=jdbc.queryForList("SELECT id FROM medical_institutions WHERE id=? AND name=? AND status='ACTIVE'",request.institutionId(),request.institutionName().trim());
            if(selected.size()!=1) throw new BusinessException("INSTITUTION_NOT_FOUND","所选机构信息已变化，请重新选择",HttpStatus.BAD_REQUEST);
            institutionId=request.institutionId();
        }

        // 完整值只写库、只给管理端；申请人接口下发的始终是掩码
        String credentialNumber = request.credentialNumber().trim();
        String masked = mask(credentialNumber);
        DoctorRepository.DoctorRow existing = repository.findProfile(user.getId()).orElse(null);
        if (existing != null) {
            requireSwitchAllowed(existing, applyRole);
        }

        String realName = request.realName().trim();
        String department = request.department().trim();
        String title = request.title().trim();

        String doctorId;
        if (existing == null) {
            repository.insertProfile(user.getId(), realName, department, title,
                credentialNumber, masked, applyRole);
            doctorId = repository.findProfile(user.getId())
                .orElseThrow(() -> new IllegalStateException("资质写入后读回失败 userId=" + user.getId()))
                .id();
        } else {
            repository.updateProfile(existing.id(), realName, department, title,
                credentialNumber, masked, applyRole);
            doctorId = existing.id();
        }

        repository.replacePrimaryBinding(doctorId, institutionId);
        if (request.proofFileId() != null && !request.proofFileId().isBlank()) jdbc.update("UPDATE doctor_profiles SET proof_file_key=? WHERE id=?", request.proofFileId(), doctorId);
        repository.insertSubmission(doctorId, user.getId());

        return repository.findProfile(user.getId()).map(this::toResponse)
            // 同一事务里刚写入却读不回来，说明写入没生效；回填一个"看起来对"的响应会掩盖问题
            .orElseThrow(() -> new IllegalStateException("资质申请后读回失败 userId=" + user.getId()));
    }

    /**
     * 互斥判断。
     *
     * 顺序有意如此：先判"换身份"，再判"已通过无需重复提交"。
     * 否则一个已通过医生的账号申请医生，会收到"无需重复提交"——
     * 听起来像是"你已经是了"，而真实原因是这两个身份不能共存。
     */
    private void requireSwitchAllowed(DoctorRepository.DoctorRow existing, String applyRole) {
        String currentRole = normalizeApplyRole(existing.applyRole());
        if (OPEN_STATUSES.contains(existing.status()) && !currentRole.equals(applyRole)) {
            throw new BusinessException("DOCTOR_APPLY_ROLE_CONFLICT",
                "APPROVED".equals(existing.status())
                    ? "你已是" + label(currentRole) + "，不能再申请" + label(applyRole) + "身份"
                    : label(currentRole) + "申请正在审核中，驳回前不能申请" + label(applyRole) + "身份",
                HttpStatus.CONFLICT);
        }
        if ("APPROVED".equals(existing.status())) {
            throw new BusinessException("DOCTOR_ALREADY_APPROVED",
                "资质已通过审核，无需重复提交", HttpStatus.CONFLICT);
        }
    }

    /** 没带 applyRole 的老请求按医生处理；带了就必须在白名单里 */
    private static String normalizeApplyRole(String value) {
        if (value == null || value.isBlank()) return ROLE_DOCTOR;
        String role = value.trim().toUpperCase();
        if (!APPLY_ROLES.contains(role)) {
            throw new BusinessException("INVALID_APPLY_ROLE",
                "系统仅支持申请医生用户，资质由管理员审核", HttpStatus.BAD_REQUEST);
        }
        return role;
    }

    private static String label(String role) {
        return ROLE_LABELS.getOrDefault(role, ROLE_DOCTOR);
    }

    /** 只留后四位：库里没有"原始证号"这一列，也不应该有 */
    private static String mask(String credentialNumber) {
        String value = credentialNumber.trim();
        String tail = value.length() <= 4 ? value : value.substring(value.length() - 4);
        return "****" + tail;
    }

    private DoctorDtos.ProfileResponse toResponse(DoctorRepository.DoctorRow row) {
        List<DoctorDtos.InstitutionBinding> bindings = repository.findBindings(row.id()).stream()
            .map(binding -> new DoctorDtos.InstitutionBinding(
                binding.id(), binding.institutionId(), binding.institutionName(),
                binding.primary(), binding.status()))
            .toList();
        return new DoctorDtos.ProfileResponse(
            row.status(), normalizeApplyRole(row.applyRole()), row.realName(), row.department(), row.title(),
            row.credentialNumberMasked(), row.validFrom(), row.validTo(), row.reviewComment(), bindings);
    }
}
