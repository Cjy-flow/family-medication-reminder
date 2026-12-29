package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * 药品目录与说明书的对外结构。
 *
 * 字段与 frontend/src/api/medicines.js 的约定一致；字段级契约的事实来源是
 * frontend/src/mock/dataset.js 的 medicines 种子结构（docs/api-contract.md 只登记了方法+路径）。
 */
public final class MedicineDtos {
    private MedicineDtos() { }

    /**
     * 说明书摘要。
     *
     * 审核人只给显示名，不下发 reviewed_by 的用户 id：
     */
    public record LeafletView(
        String title,
        String versionLabel,
        String reviewerName,
        String publishedAt,
        String content) implements java.io.Serializable { }

    public record MedicineResponse(
        String id,
        String displayName,
        String genericName,

        // 条码为空时不下发空字段：前端"扫码/输码"入口据 null 判断该药是否支持条码查找
        @JsonInclude(JsonInclude.Include.NON_NULL) String barcode,

        String categoryType,
        String categoryName,
        int categoryVersion,
        String status,

        // V34 新增的三个可选字段：未登记时整项省略，避免前端渲染出空行
        @JsonInclude(JsonInclude.Include.NON_NULL) String spec,
        @JsonInclude(JsonInclude.Include.NON_NULL) String batchNo,
        @JsonInclude(JsonInclude.Include.NON_NULL) String applicablePopulation,

        // 冠以 @JsonProperty 是必须的：Jackson 处理 record 的布尔成员时，
        // 访问器 isSpecial() 会被当成 getter，属性名有被推断成 special 的可能。
        // 那样前端读 findings.isSpecial 会拿到 undefined，而且不会报错——静默失效最难查。
        @JsonProperty("isSpecial") boolean isSpecial,

        // 只有特殊管理药品才有这一项；普通药品不下发空字段，避免前端拿它渲染空行
        @JsonInclude(JsonInclude.Include.NON_NULL) String specialBasis,

        // 说明书可能尚未发布，此时为 null，前端会显示"说明书尚未发布"
        @JsonInclude(JsonInclude.Include.NON_NULL) LeafletView leaflet) implements java.io.Serializable { }

    /**
     * 扫码结果。
     *
     * 不用 404 表达"未收录"：扫码没扫到是本流程里再正常不过的一种结果，
     * 前端需要的是"没找到，可以手动录入"这个可继续的状态，而不是一个异常。
     */
    public record BarcodeLookupResponse(boolean found, MedicineResponse medicine) { }

    /** 药品详情页的相互作用条目 */
    public record InteractionView(
        String id,
        String interactingGeneric,
        String riskLevel,
        String riskLabel,
        String summary,
        String advice,
        String sourceTitle,
        String sourceVersion) { }

    /**
     * 按档案检查的结果。
     *
     * 相互作用按"当前在服的两两组合"给出；过敏提示按"过敏史文本里出现了药品通用名"给出。
     * 两类都只是提示，不阻断保存——系统不替代医生判断。
     */
    public record InteractionHit(
        String medicineId,
        String medicineName,
        String interactingName,
        String riskLevel,
        String riskLabel,
        String summary,
        String advice,
        String sourceTitle,
        String sourceVersion) { }

    public record AllergyHit(String medicineId, String medicineName, String allergyTerm) { }

    public record InteractionCheckResponse(
        String profileId,
        List<InteractionHit> interactions,
        List<AllergyHit> allergies,
        String disclaimer) { }
}
