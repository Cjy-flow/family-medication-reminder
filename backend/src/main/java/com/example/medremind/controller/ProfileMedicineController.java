package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileMedicineDtos;
import com.example.medremind.service.ProfileMedicineService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 档案内药品资料接口。
 *
 * 扫码辅助录入不在这里新增接口：复用 GET /api/v1/medicines/barcode/{code}，
 * 前端扫码拿到建议值后由用户核对，再走本接口的 POST 保存。
 */
@RestController
@RequestMapping("/api/v1/medication-profiles/{profileId}/medicines")
public class ProfileMedicineController {

    private final ProfileMedicineService medicines;

    public ProfileMedicineController(ProfileMedicineService medicines) {
        this.medicines = medicines;
    }

    @GetMapping
    public List<ProfileMedicineDtos.ProfileMedicineResponse> list(@AuthenticationPrincipal User user,
                                                                  @PathVariable String profileId) {
        return medicines.list(user, profileId);
    }

    @GetMapping("/{id}")
    public ProfileMedicineDtos.ProfileMedicineResponse get(@AuthenticationPrincipal User user,
                                                           @PathVariable String profileId,
                                                           @PathVariable String id) {
        return medicines.get(user, profileId, id);
    }

    @PostMapping
    public ResponseEntity<ProfileMedicineDtos.ProfileMedicineResponse> create(
        @AuthenticationPrincipal User user,
        @PathVariable String profileId,
        @Valid @RequestBody ProfileMedicineDtos.CreateProfileMedicineRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(medicines.create(user, profileId, request));
    }

    @PutMapping("/{id}")
    public ProfileMedicineDtos.ProfileMedicineResponse update(
        @AuthenticationPrincipal User user,
        @PathVariable String profileId,
        @PathVariable String id,
        @Valid @RequestBody ProfileMedicineDtos.UpdateProfileMedicineRequest request) {
        return medicines.update(user, profileId, id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal User user,
                                       @PathVariable String profileId,
                                       @PathVariable String id) {
        medicines.delete(user, profileId, id);
        return ResponseEntity.noContent().build();
    }
}
