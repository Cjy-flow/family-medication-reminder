package com.example.medremind.controller;

import com.example.medremind.dto.MedicineDtos;
import com.example.medremind.service.MedicineService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 药品目录与说明书接口。路径与 docs/api-contract.md、frontend/src/api/medicines.js 保持一致。
 *
 * 药品目录是公共资料，不做档案级过滤，但仍要求登录
 * （/api/v1/auth/** 之外默认需要鉴权，见 SecurityConfig）。
 */
@RestController
@RequestMapping("/api/v1/medicines")
public class MedicineController {

    private final MedicineService medicines;

    public MedicineController(MedicineService medicines) {
        this.medicines = medicines;
    }

    /** @param categoryType 可选，取值 OTC / PRESCRIPTION / SPECIAL / CONTROLLED */
    @GetMapping
    public List<MedicineDtos.MedicineResponse> list(@RequestParam(required = false) String keyword,
                                                    @RequestParam(required = false) String categoryType) {
        return medicines.list(keyword, categoryType);
    }

    @GetMapping("/{id}")
    public MedicineDtos.MedicineResponse get(@PathVariable String id) {
        return medicines.get(id);
    }
}
