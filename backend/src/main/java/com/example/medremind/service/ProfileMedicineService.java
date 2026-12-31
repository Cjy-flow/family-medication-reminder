package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileMedicineDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.ProfileMedicineRepository;
import com.example.medremind.repository.ProfileMedicineRepository.ProfileMedicineRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 档案内药品资料业务。
 *
 * 权限口径：
 * - 读：查看档案或管理档案药品
 * - 写删：requireManageMedicines（含已获管理权限的家属）
 *
 * 与档案其他模块共用一个可访问规则来源，不在这里另写一份，避免规则漂移。
 */
@Service
public class ProfileMedicineService {

    private final ProfileMedicineRepository medicines;
    private final MedicationProfileService profiles;
    private final AuditService audit;

    public ProfileMedicineService(ProfileMedicineRepository medicines,
                                  MedicationProfileService profiles, AuditService audit) {
        this.medicines = medicines;
        this.profiles = profiles;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<ProfileMedicineDtos.ProfileMedicineResponse> list(User user, String profileId) {
        if (!profiles.hasPermission(user, profileId, "MANAGE_PROFILE_MEDICINES"))
            profiles.requirePermission(user, profileId, "VIEW_PROFILE");
        return medicines.findByProfileId(profileId).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public ProfileMedicineDtos.ProfileMedicineResponse get(User user, String profileId, String id) {
        if (!profiles.hasPermission(user, profileId, "MANAGE_PROFILE_MEDICINES"))
            profiles.requirePermission(user, profileId, "VIEW_PROFILE");
        ProfileMedicineRow row = medicines.findById(id);
        if (row == null || !profileId.equals(row.profileId())) throw notFound();
        return toResponse(row);
    }

    @Transactional
    public ProfileMedicineDtos.ProfileMedicineResponse create(User user, String profileId,
                                                              ProfileMedicineDtos.CreateProfileMedicineRequest request) {
        profiles.requireManageMedicines(user, profileId);
        String displayName = blankToNull(request.displayName());
        if (displayName == null) throw new BusinessException("INVALID_MEDICINE_NAME", "请填写药品名称", HttpStatus.BAD_REQUEST);
        String medicineId = blankToNull(request.medicineId());
        String id = UUID.randomUUID().toString();
        medicines.insert(id, profileId, medicineId, displayName,
            blankToNull(request.barcode()), blankToNull(request.spec()), blankToNull(request.batchNo()),
            normalizeExpiryDate(request.expiryDate()), user.getId(), blankToNull(request.intendedPopulation()), blankToNull(request.usageNote()));
        audit.record(user, "PROFILE_MEDICINE_CREATE", "档案药品资料", id, "SUCCESS",
            Map.of("profileId", profileId, "displayName", displayName));
        return toResponse(medicines.findById(id));
    }

    @Transactional
    public ProfileMedicineDtos.ProfileMedicineResponse update(User user, String profileId, String id,
                                                              ProfileMedicineDtos.UpdateProfileMedicineRequest request) {
        profiles.requireManageMedicines(user, profileId);
        ProfileMedicineRow current = medicines.findById(id);
        if (current == null || !profileId.equals(current.profileId())) throw notFound();
        String displayName = request.displayName() == null
            ? current.displayName() : blankToNull(request.displayName());
        if (displayName == null) throw new BusinessException("INVALID_MEDICINE_NAME", "请填写药品名称", HttpStatus.BAD_REQUEST);
        medicines.update(id, displayName,
            request.barcode() == null ? current.barcode() : blankToNull(request.barcode()),
            request.spec() == null ? current.spec() : blankToNull(request.spec()),
            request.batchNo() == null ? current.batchNo() : blankToNull(request.batchNo()),
            request.expiryDate() == null ? current.expiryDate() : normalizeExpiryDate(request.expiryDate()),
            request.intendedPopulation()==null ? current.intendedPopulation() : blankToNull(request.intendedPopulation()),
            request.usageNote()==null ? current.usageNote() : blankToNull(request.usageNote()));
        audit.record(user, "PROFILE_MEDICINE_UPDATE", "档案药品资料", id, "SUCCESS",
            Map.of("profileId", profileId, "displayName", displayName));
        return toResponse(medicines.findById(id));
    }

    @Transactional
    public void delete(User user, String profileId, String id) {
        profiles.requireManageMedicines(user, profileId);
        ProfileMedicineRow current = medicines.findById(id);
        if (current == null || !profileId.equals(current.profileId())) throw notFound();
        medicines.softDelete(id);
        audit.record(user, "PROFILE_MEDICINE_DELETE", "档案药品资料", id, "SUCCESS",
            Map.of("profileId", profileId, "displayName", current.displayName()));
    }

    private ProfileMedicineDtos.ProfileMedicineResponse toResponse(ProfileMedicineRow row) {
        return new ProfileMedicineDtos.ProfileMedicineResponse(
            row.id(), row.profileId(), row.medicineId(), row.displayName(),
            row.barcode(), row.spec(), row.batchNo(), row.expiryDate(), row.status(), row.createdAt(), row.intendedPopulation(), row.usageNote());
    }

    /** 与档案其他模块一致：无权限与不存在都按 404 处理，不把 id 是否存在变成可探测信息 */
    private static BusinessException notFound() {
        return new BusinessException("PROFILE_NOT_FOUND", "该药品资料不存在或你没有访问权限", HttpStatus.NOT_FOUND);
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 有效期是可选的，但一旦填了就必须是可解析日期，否则脏值会撞 DATE 列变成 500 */
    private static String normalizeExpiryDate(String value) {
        String text = blankToNull(value);
        if (text == null) return null;
        try {
            return LocalDate.parse(text).toString();
        } catch (Exception invalid) {
            throw new BusinessException("INVALID_EXPIRY_DATE", "有效期格式应为 YYYY-MM-DD", HttpStatus.BAD_REQUEST);
        }
    }
}
