package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.DoctorDtos;
import com.example.medremind.repository.DoctorRepository;
import com.example.medremind.service.DoctorService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 医生资质自助接口。路径与 frontend/src/api/doctor.js 一致。
 *
 * 所有接口都要求登录（见 SecurityConfig 的 anyRequest().authenticated()），
 * 但不需要任何角色：正是"还不是医生的人"来申请成为医生。
 */
@RestController
@RequestMapping("/api/v1")
public class DoctorController {

    private final DoctorService doctors;
    private final DoctorRepository repository;

    public DoctorController(DoctorService doctors, DoctorRepository repository) {
        this.doctors = doctors;
        this.repository = repository;
    }

    @GetMapping("/doctor/profile")
    public DoctorDtos.ProfileResponse profile(@AuthenticationPrincipal User user) {
        return doctors.profile(user);
    }

    /**
     * 提交资质申请。
     *
     * 用 201 表达"新建了一份待审申请"；重新提交（被驳回后换资料/换身份）同样走这里，
     * 页面不区分，因为对用户来说都是"我把资料交上去了"。
     */
    @PostMapping("/doctor/applications")
    public ResponseEntity<DoctorDtos.ProfileResponse> apply(@AuthenticationPrincipal User user,
                                                           @Valid @RequestBody DoctorDtos.ApplyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(doctors.apply(user, request));
    }

    /**
     * 申请页的执业机构选项。
     *
     * 只返回启用中的机构，且不含任何管理员字段——这是给普通申请人看的，
     * 不是管理端的机构清单。
     */
    @GetMapping("/institutions")
    public List<DoctorDtos.InstitutionOption> institutions() {
        return repository.listActiveInstitutions().stream()
            .map(item -> new DoctorDtos.InstitutionOption(item.id(), item.name(), item.institutionCode(), item.institutionType()))
            .toList();
    }
}
