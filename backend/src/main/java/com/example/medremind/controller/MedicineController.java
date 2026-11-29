package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.MedicineDtos;
import com.example.medremind.service.InteractionService;
import com.example.medremind.service.MedicineService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
    private final InteractionService interactions;

    public MedicineController(MedicineService medicines, InteractionService interactions) {
        this.medicines = medicines;
        this.interactions = interactions;
    }

    /** @param categoryType 可选，取值 OTC / PRESCRIPTION / SPECIAL / CONTROLLED */
    @GetMapping
    public List<MedicineDtos.MedicineResponse> list(@RequestParam(required = false) String keyword,
                                                    @RequestParam(required = false) String categoryType) {
        return medicines.list(keyword, categoryType);
    }

    /**
     * 按当前档案检查在服药品的两两相互作用与过敏冲突。
     * profileId 缺省时用当前选中档案；权限校验与档案模块一致。
     */
    @GetMapping("/interactions")
    public MedicineDtos.InteractionCheckResponse checkInteractions(
        @AuthenticationPrincipal User user,
        @RequestParam(required = false) String profileId) {
        return interactions.check(user, profileId);
    }

    /** 药品详情页展示该药在知识库中记录的相互作用 */
    @GetMapping("/{id}/interactions")
    public List<MedicineDtos.InteractionView> interactions(@PathVariable String id) {
        return interactions.forMedicine(id);
    }

    /**
     * 扫码辅助录入：先按条码查目录，查不到前端转手动录入。
     * 路径放在 /{id} 之前声明，避免 "barcode" 被当成药品 id。
     */
    @GetMapping("/barcode/{code}")
    public MedicineDtos.BarcodeLookupResponse byBarcode(@PathVariable String code) {
        return medicines.byBarcode(code);
    }

    @GetMapping("/{id}")
    public MedicineDtos.MedicineResponse get(@PathVariable String id) {
        return medicines.get(id);
    }
}
