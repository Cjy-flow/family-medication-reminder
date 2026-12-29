package com.example.medremind.repository;

import com.example.medremind.service.CryptoService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 药物相互作用与过敏原的数据访问。
 *
 * 两张表都是"可核对的本地知识"：每条相互作用都带来源标题与版本，
 * 前端展示时必须把来源一起显示，否则用户无法判断这条提示的依据。
 */
@Repository
public class InteractionRepository {

    public record InteractionRow(String id, String medicineId, String medicineName,
                                 String interactingGeneric, String riskLevel,
                                 String summary, String advice, String sourceTitle, String sourceVersion) { }

    /** 档案当前在服计划里去重后的药品（只取未删除、进行中的计划） */
    public record PlanMedicine(String medicineId, String name, String genericName) { }

    public record AllergenRow(String medicineId, String term) { }

    private final JdbcTemplate jdbc;
    private final CryptoService crypto;

    public InteractionRepository(JdbcTemplate jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    public List<PlanMedicine> activePlanMedicines(String profileId) {
        return jdbc.query("""
            SELECT DISTINCT m.id, m.display_name, m.generic_name
              FROM medication_plans p
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.profile_id = ? AND p.status = 'ACTIVE' AND p.deleted_at IS NULL
               AND (p.end_date IS NULL OR p.end_date >= CURRENT_DATE)
             ORDER BY m.display_name
            """, (rs, i) -> new PlanMedicine(rs.getString("id"), rs.getString("display_name"),
            rs.getString("generic_name")), profileId);
    }

    public List<InteractionRow> activeForMedicines(List<String> medicineIds) {
        if (medicineIds == null || medicineIds.isEmpty()) return List.of();
        String placeholders = String.join(",", medicineIds.stream().map(id -> "?").toList());
        String sql = """
            SELECT i.id, i.medicine_id, m.display_name, i.interacting_generic, i.risk_level,
                   i.summary, i.advice, i.source_title, i.source_version
              FROM medicine_interactions i
              JOIN medicines m ON m.id = i.medicine_id
             WHERE i.status = 'ACTIVE' AND i.medicine_id IN (%s)
             ORDER BY CASE i.risk_level WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 WHEN 'LOW' THEN 2 ELSE 3 END, m.display_name
            """.formatted(placeholders);
        return jdbc.query(sql, (rs, index) -> new InteractionRow(
            rs.getString("id"), rs.getString("medicine_id"), rs.getString("display_name"),
            rs.getString("interacting_generic"), rs.getString("risk_level"),
            rs.getString("summary"), rs.getString("advice"),
            rs.getString("source_title"), rs.getString("source_version")), medicineIds.toArray());
    }

    public List<InteractionRow> listByMedicine(String medicineId) {
        return jdbc.query("""
            SELECT i.id, i.medicine_id, m.display_name, i.interacting_generic, i.risk_level,
                   i.summary, i.advice, i.source_title, i.source_version
              FROM medicine_interactions i
              JOIN medicines m ON m.id = i.medicine_id
             WHERE i.medicine_id = ? AND i.status = 'ACTIVE'
             ORDER BY CASE i.risk_level WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 WHEN 'LOW' THEN 2 ELSE 3 END, i.interacting_generic
            """, (rs, index) -> new InteractionRow(
            rs.getString("id"), rs.getString("medicine_id"), rs.getString("display_name"),
            rs.getString("interacting_generic"), rs.getString("risk_level"),
            rs.getString("summary"), rs.getString("advice"),
            rs.getString("source_title"), rs.getString("source_version")), medicineId);
    }

    public List<AllergenRow> allergensFor(List<String> medicineIds) {
        if (medicineIds == null || medicineIds.isEmpty()) return List.of();
        String placeholders = String.join(",", medicineIds.stream().map(id -> "?").toList());
        return jdbc.query("SELECT medicine_id, allergen_term FROM medicine_allergens WHERE medicine_id IN (%s)"
            .formatted(placeholders),
            (rs, index) -> new AllergenRow(rs.getString("medicine_id"), rs.getString("allergen_term")),
            medicineIds.toArray());
    }

    public String allergyHistory(String profileId) {
        List<String> rows = jdbc.queryForList(
            "SELECT allergy_history FROM medication_profiles WHERE id = ?", String.class, profileId);
        // 过敏史在库里是 AES 密文， allergen 映射匹配必须用明文，否则永远命中不了
        return rows.isEmpty() ? null : crypto.decrypt(rows.get(0));
    }
}
