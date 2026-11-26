package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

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
        String content) { }

    public record MedicineResponse(
        String id,
        String displayName,
        String genericName,
        String categoryType,
        String categoryName,
        int categoryVersion,
        String status,

        // 冠以 @JsonProperty 是必须的：Jackson 处理 record 的布尔成员时，
        // 访问器 isSpecial() 会被当成 getter，属性名有被推断成 special 的可能。
        // 那样前端读 findings.isSpecial 会拿到 undefined，而且不会报错——静默失效最难查。
        @JsonProperty("isSpecial") boolean isSpecial,

        // 只有特殊管理药品才有这一项；普通药品不下发空字段，避免前端拿它渲染空行
        @JsonInclude(JsonInclude.Include.NON_NULL) String specialBasis,

        // 说明书可能尚未发布，此时为 null，前端会显示"说明书尚未发布"
        @JsonInclude(JsonInclude.Include.NON_NULL) LeafletView leaflet) { }
}
