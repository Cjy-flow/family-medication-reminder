package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileDtos;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.MedicationProfileDraftService;
import org.springframework.http.CacheControl;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 用药档案接口。路径与 docs/api-contract.md、frontend/src/api/profiles.js 保持一致。
 *
 * 所有接口都要求登录（/api/v1/auth/** 之外的路径默认需要鉴权，见 SecurityConfig）。
 */
@RestController
@RequestMapping("/api/v1/medication-profiles")
public class MedicationProfileController {

    private final MedicationProfileService profiles;

    private final MedicationProfileDraftService drafts;

    public MedicationProfileController(MedicationProfileService profiles, MedicationProfileDraftService drafts) {
        this.profiles = profiles;
        this.drafts = drafts;
    }

    @GetMapping
    public List<ProfileDtos.ProfileResponse> list(@AuthenticationPrincipal User user) {
        return profiles.list(user);
    }

    @PostMapping
    public ResponseEntity<ProfileDtos.ProfileResponse> create(@AuthenticationPrincipal User user,
                                                             @Valid @RequestBody ProfileDtos.CreateProfileRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(profiles.create(user, request));
    }

    @GetMapping("/drafts")
    public ResponseEntity<List<ProfileDtos.DraftSummary>> listDrafts(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drafts.list(user));
    }

    @GetMapping("/drafts/{id}")
    public ResponseEntity<ProfileDtos.DraftResponse> getDraft(@AuthenticationPrincipal User user, @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drafts.get(user, id));
    }

    @PostMapping("/drafts")
    public ResponseEntity<ProfileDtos.DraftResponse> createDraft(@AuthenticationPrincipal User user,
                                                                @Valid @RequestBody ProfileDtos.DraftForm data) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(drafts.save(user, null, data));
    }

    @PutMapping("/drafts/{id}")
    public ResponseEntity<ProfileDtos.DraftResponse> saveDraft(@AuthenticationPrincipal User user, @PathVariable String id,
                                                              @Valid @RequestBody ProfileDtos.DraftForm data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drafts.save(user, id, data));
    }

    @PutMapping("/{id}")
    public ProfileDtos.UpdateProfileResponse update(@AuthenticationPrincipal User user,
                                                    @PathVariable String id,
                                                    @Valid @RequestBody ProfileDtos.UpdateProfileRequest request) {
        return profiles.update(user, id, request);
    }

    /**
     * 删除档案：软删除（status=ARCHIVED），历史服药记录与审计保留。
     * 只有档案所有者或主要联系人可以删除，被授权家属不行。
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal User user, @PathVariable String id) {
        profiles.delete(user, id);
        return ResponseEntity.noContent().build();
    }
}
