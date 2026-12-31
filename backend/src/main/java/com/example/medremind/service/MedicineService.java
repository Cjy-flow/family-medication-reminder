package com.example.medremind.service;

import com.example.medremind.dto.MedicineDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.MedicineRepository;
import com.example.medremind.repository.MedicineRepository.MedicineRow;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

/**
 * 药品目录业务。面向普通用户的查询是只读的，不需要审计。
 *
 * 药品目录的写操作（新建、修改、上下架）统一走 AdminService，由管理端专用接口承载，
 * 并逐笔记录审计；这里只负责"已发布药品"的检索与展示，不提供任何写入口。
 * 药品目录是所有登录用户共享的公共资料（不是某个人的数据），所以这里不做档案级权限过滤；
 * 与说明书同源的逻辑见 ai/AiAuthorizedContextRepository 的 appendLeaflets——
 * 那边取的是同样的"已发布药品 + 已发布说明书"，两处条件必须一致，
 * 否则会出现"问答里引用得到的说明书，在药品页却查不到"。
 */
@Service
public class MedicineService {

    /** 与 medicine_categories.category_type 的 CHECK 约束保持一致 */
    private static final Set<String> CATEGORY_TYPES =
        Set.of("OTC", "PRESCRIPTION", "SPECIAL", "CONTROLLED");

    private final MedicineRepository medicines;

    public MedicineService(MedicineRepository medicines) {
        this.medicines = medicines;
    }

    @Cacheable(cacheNames = "medicineCatalog", condition = "@catalogCacheConfiguration.available()", key = "(#keyword == null ? '' : #keyword) + '|' + (#categoryType == null ? '' : #categoryType)")
    @Transactional(readOnly = true)
    public List<MedicineDtos.MedicineResponse> list(String keyword, String categoryType) {
        String type = categoryType == null ? null : categoryType.trim();
        // 白名单校验：传错分类时直接说清楚，而不是静默返回空列表——
        // 空列表会被当成"这个分类下没有药"，把参数写错伪装成数据缺失。
        if (type != null && !type.isEmpty() && !CATEGORY_TYPES.contains(type)) {
            throw new BusinessException("INVALID_CATEGORY_TYPE",
                "分类取值应为 OTC / PRESCRIPTION / SPECIAL / CONTROLLED 之一", HttpStatus.BAD_REQUEST);
        }
        return medicines.search(keyword, type).stream().map(MedicineService::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public MedicineDtos.MedicineResponse get(String id) {
        MedicineRow row = medicines.findPublishedById(id);
        if (row == null) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在或未发布", HttpStatus.NOT_FOUND);
        }
        return toResponse(row);
    }

    /**
     * 扫码查询。条码做基本清洗（去空格、去 GS1 的 ]C1 前缀）后精确匹配。
     * 查不到返回 found=false，让前端可以继续手动录入，而不是把用户卡在错误页。
     */
    @Transactional(readOnly = true)
    public MedicineDtos.BarcodeLookupResponse byBarcode(String raw) {
        String code = raw == null ? "" : raw.trim().replace(" ", "");
        if (code.startsWith("]C1")) code = code.substring(3);
        if (code.length() < 6 || code.length() > 64) {
            throw new BusinessException("INVALID_BARCODE", "条码格式不正确，请重新扫描或手动输入", HttpStatus.BAD_REQUEST);
        }
        MedicineRow row = medicines.findPublishedByBarcode(code);
        return new MedicineDtos.BarcodeLookupResponse(row != null, row == null ? null : toResponse(row));
    }

    private static MedicineDtos.MedicineResponse toResponse(MedicineRow row) {
        MedicineDtos.LeafletView leaflet = row.leafletTitle() == null ? null : new MedicineDtos.LeafletView(
            row.leafletTitle(), row.leafletVersion(), row.reviewerName(), row.publishedAt(), row.leafletContent());

        return new MedicineDtos.MedicineResponse(
            row.id(), row.displayName(), row.genericName(), row.barcode(), row.categoryType(), row.categoryName(),
            row.categoryVersion(), row.status(), row.spec(), row.batchNo(), row.applicablePopulation(),
            row.special(), row.specialBasis(), leaflet);
    }
}
