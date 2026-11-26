package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileDtos;
import com.example.medremind.service.MedicationProfileService;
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

    public MedicationProfileController(MedicationProfileService profiles) {
        this.profiles = profiles;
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

    @PutMapping("/{id}")
    public ProfileDtos.UpdateProfileResponse update(@AuthenticationPrincipal User user,
                                                    @PathVariable String id,
                                                    @RequestBody ProfileDtos.UpdateProfileRequest request) {
        return profiles.update(user, id, request);
    }
}
