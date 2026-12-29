package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

/**
 * 药品目录的数据访问。
 *
 * 说明书用相关子查询取"最新一条已发布"，而不是直接 JOIN medicine_leaflets：
 * 一张说明书表按 (medicine_id, version_label) 唯一，同一药品会有多个版本并存，
 * 直接 JOIN 会让同一个药品按版本数重复出现在列表里。
 */
@Repository
public class MedicineRepository {

    /** 药品 + 分类 + 特殊管理 + 说明书 + 审核人的扁平结果 */
    public record MedicineRow(String id, String displayName, String genericName, String barcode, String categoryType,
                              String categoryName, int categoryVersion, String status,
                              String spec, String batchNo, String applicablePopulation,
                              boolean special, String specialBasis,
                              String leafletTitle, String leafletVersion, String leafletContent,
                              String reviewerName, String publishedAt) { }

    private static final String BASE_SQL = """
        SELECT m.id, m.display_name, m.generic_name, m.barcode, m.category_version, m.status,
               m.spec, m.batch_no, m.applicable_population,
               c.category_type, c.name AS category_name,
               spc.regulatory_basis AS special_basis,
               l.title AS leaflet_title, l.version_label AS leaflet_version, l.content AS leaflet_content,
               l.published_at, u.display_name AS reviewer_name
          FROM medicines m
          JOIN medicine_categories c ON c.id = m.category_id
          LEFT JOIN special_medicine_catalog spc
                 ON spc.medicine_id = m.id
                AND spc.status = 'ACTIVE'
                AND (spc.effective_to IS NULL OR spc.effective_to > NOW())
          LEFT JOIN medicine_leaflets l
                 ON l.id = (SELECT l2.id FROM medicine_leaflets l2
                             WHERE l2.medicine_id = m.id AND l2.status = 'PUBLISHED'
                             ORDER BY l2.published_at DESC, l2.id DESC LIMIT 1)
          LEFT JOIN users u ON u.id = l.reviewed_by
        """;

    private final JdbcTemplate jdbc;

    public MedicineRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private RowMapper<MedicineRow> mapper() {
        return (rs, index) -> {
            java.sql.Timestamp publishedAt = rs.getTimestamp("published_at");
            return new MedicineRow(
                rs.getString("id"),
                rs.getString("display_name"),
                rs.getString("generic_name"),
                rs.getString("barcode"),
                rs.getString("category_type"),
                rs.getString("category_name"),
                rs.getInt("category_version"),
                rs.getString("status"),
                rs.getString("spec"),
                rs.getString("batch_no"),
                rs.getString("applicable_population"),
                rs.getString("special_basis") != null,
                rs.getString("special_basis"),
                rs.getString("leaflet_title"),
                rs.getString("leaflet_version"),
                rs.getString("leaflet_content"),
                rs.getString("reviewer_name"),
                // 下发 ISO-8601 而不是 JDBC 的 "yyyy-MM-dd HH:mm:ss"：
                // 后者在部分浏览器里 new Date() 解析结果不一致，时间可能整体偏掉。
                publishedAt == null ? null : publishedAt.toLocalDateTime().toString());
        };
    }

    /** 仅返回已发布药品。keyword 与 categoryType 都可为空 */
    public List<MedicineRow> search(String keyword, String categoryType) {
        StringBuilder sql = new StringBuilder(BASE_SQL)
            .append(" WHERE m.status = 'PUBLISHED' AND c.status = 'ACTIVE'");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (m.display_name LIKE ? OR m.generic_name LIKE ?)");
            String like = "%" + escapeLike(keyword.trim()) + "%";
            args.add(like);
            args.add(like);
        }
        if (categoryType != null && !categoryType.isBlank()) {
            sql.append(" AND c.category_type = ?");
            args.add(categoryType);
        }
        sql.append(" ORDER BY m.display_name");

        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    /** 只按 id 取一条已发布药品；草稿与已停用的一律按"不存在"处理 */
    public MedicineRow findPublishedById(String id) {
        List<MedicineRow> rows = jdbc.query(
            BASE_SQL + " WHERE m.id = ? AND m.status = 'PUBLISHED' AND c.status = 'ACTIVE'", mapper(), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 按条码取已发布药品。
     * 条码是扫码录入唯一的查询键，必须是精确匹配；查不到就返回空，由调用方提示"未收录"。
     */
    public MedicineRow findPublishedByBarcode(String barcode) {
        List<MedicineRow> rows = jdbc.query(
            BASE_SQL + " WHERE m.barcode = ? AND m.status = 'PUBLISHED' AND c.status = 'ACTIVE'", mapper(), barcode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 转义 LIKE 的通配符。
     * 不转义的话，用户搜一个 "%" 就会把整个目录都匹配出来，看起来像搜索失效。
     * MySQL 的 LIKE 默认以反斜杠作转义符，所以这里不需要额外的 ESCAPE 子句。
     */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
