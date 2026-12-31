package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 档案内药品资料的数据访问（V38 迁移）。
 *
 * 与公共药品目录 medicines 解耦：medicine_id 为空表示目录未收录、用户纯手动录入。
 * 所有 SQL 用 ? 占位，药名等用户输入不得拼接进 SQL。
 */
@Repository
public class ProfileMedicineRepository {

    public record ProfileMedicineRow(String id, String profileId, String medicineId, String displayName,
                                     String barcode, String spec, String batchNo,
                                     String expiryDate, String status, String createdAt, String intendedPopulation, String usageNote) { }

    private final JdbcTemplate jdbc;

    public ProfileMedicineRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private RowMapper<ProfileMedicineRow> mapper() {
        return (rs, index) -> new ProfileMedicineRow(
            rs.getString("id"),
            rs.getString("profile_id"),
            rs.getString("medicine_id"),
            rs.getString("display_name"),
            rs.getString("barcode"),
            rs.getString("spec"),
            rs.getString("batch_no"),
            rs.getString("expiry_date"),
            rs.getString("status"),
            rs.getString("created_at"),rs.getString("intended_population"),rs.getString("usage_note"));
    }

    /** 参加与预警的日常读取：只看 ACTIVE，按有效期从近到远 */
    public List<ProfileMedicineRow> findByProfileId(String profileId) {
        return jdbc.query("""
            SELECT id, profile_id, medicine_id, display_name, barcode, spec, batch_no,
                   expiry_date, status, created_at, intended_population, usage_note
              FROM profile_medicines
             WHERE profile_id = ? AND status = 'ACTIVE'
             ORDER BY (expiry_date IS NULL), expiry_date, display_name
            """, mapper(), profileId);
    }

    public ProfileMedicineRow findById(String id) {
        List<ProfileMedicineRow> rows = jdbc.query("""
            SELECT id, profile_id, medicine_id, display_name, barcode, spec, batch_no,
                   expiry_date, status, created_at, intended_population, usage_note
              FROM profile_medicines
             WHERE id = ? AND status = 'ACTIVE'
            """, mapper(), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 统计/档案页预警：只取有有效期、且在 N 天窗口内的 ACTIVE 记录 */
    public List<ProfileMedicineRow> findExpiringByProfile(String profileId, int days) {
        return jdbc.query("""
            SELECT id, profile_id, medicine_id, display_name, barcode, spec, batch_no,
                   expiry_date, status, created_at, intended_population, usage_note
              FROM profile_medicines
             WHERE profile_id = ? AND status = 'ACTIVE'
               AND expiry_date IS NOT NULL
               AND expiry_date <= ?
             ORDER BY expiry_date
            """, mapper(), profileId, java.sql.Date.valueOf(java.time.LocalDate.now().plusDays(days)));
    }

    public void insert(String id, String profileId, String medicineId, String displayName, String barcode,
                       String spec, String batchNo, String expiryDate, String createdBy, String population, String usage) {
        jdbc.update("""
            INSERT INTO profile_medicines
                (id, profile_id, medicine_id, display_name, barcode, spec, batch_no, expiry_date, status, created_by, intended_population, usage_note)
            VALUES (?,?,?,?,?,?,?,?,'ACTIVE',?,?,?)
            """, id, profileId, medicineId, displayName, barcode, spec, batchNo, expiryDate, createdBy, population, usage);
    }

    /** 由服务层传入最终值（含显式清空后的 null），不做动态 SQL 拼装 */
    public void update(String id, String displayName, String barcode, String spec,
                       String batchNo, String expiryDate, String population, String usage) {
        jdbc.update("""
            UPDATE profile_medicines
               SET display_name = ?, barcode = ?, spec = ?, batch_no = ?, expiry_date = ?, intended_population = ?, usage_note = ?
             WHERE id = ? AND status = 'ACTIVE'
            """, displayName, barcode, spec, batchNo, expiryDate, population, usage, id);
    }

    public void softDelete(String id) {
        jdbc.update("""
            UPDATE profile_medicines SET status = 'REMOVED' WHERE id = ? AND status = 'ACTIVE'
            """, id);
    }
}
