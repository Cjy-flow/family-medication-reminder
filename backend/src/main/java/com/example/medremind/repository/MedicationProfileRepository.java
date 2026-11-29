package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 用药档案的数据访问。
 *
 * 用 JdbcTemplate 而不是引入 JPA 实体：库表结构由 database/migrations 的迁移脚本定义，
 * 为一个模块补实体映射等于把同一套结构写第二遍，两边迟早不一致。
 * 这个取舍与 ai/AiAuthorizedContextRepository 保持一致。
 *
 * 本类只负责取数，不做权限判断——"能不能改"属于业务规则，放在 service 里。
 */
@Repository
public class MedicationProfileRepository {

    /** 档案原始行，与 medication_profiles 的列一一对应 */
    public record ProfileRow(String id, String ownerUserId, String profileType, String displayName,
                             String birthDate, String medicalHistory, String allergyHistory,
                             String primaryContactUserId,
                             String emergencyContactName, String emergencyContactPhoneMasked,
                             String creationReason, String status) { }

    private static final String COLUMNS =
        "p.id, p.owner_user_id, p.profile_type, p.display_name, p.birth_date, "
        + "p.medical_history, p.allergy_history, p.primary_contact_user_id, "
        + "p.emergency_contact_name, p.emergency_contact_phone_masked, p.creation_reason, p.status";

    private final JdbcTemplate jdbc;

    public MedicationProfileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private RowMapper<ProfileRow> mapper() {
        return (rs, index) -> new ProfileRow(
            rs.getString("id"),
            rs.getString("owner_user_id"),
            rs.getString("profile_type"),
            rs.getString("display_name"),
            rs.getString("birth_date"),
            rs.getString("medical_history"),
            rs.getString("allergy_history"),
            rs.getString("primary_contact_user_id"),
            rs.getString("emergency_contact_name"),
            rs.getString("emergency_contact_phone_masked"),
            rs.getString("creation_reason"),
            rs.getString("status"));
    }

    public ProfileRow findById(String id) {
        List<ProfileRow> rows = jdbc.query(
            "SELECT " + COLUMNS + " FROM medication_profiles p WHERE p.id = ?", mapper(), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 管理员视角：全部启用中的档案 */
    public List<ProfileRow> findAllActive() {
        return jdbc.query(
            "SELECT " + COLUMNS + " FROM medication_profiles p WHERE p.status = 'ACTIVE' ORDER BY p.created_at",
            mapper());
    }

    /**
     * 本人 / 主要联系人 / 有效家庭关系可访问的档案。
     * 用 EXISTS 而不是 JOIN，避免一个档案有多条有效家庭关系时出现重复行。
     */
    public List<ProfileRow> findAccessibleByUser(String userId) {
        return jdbc.query("""
            SELECT %s
              FROM medication_profiles p
             WHERE p.status = 'ACTIVE'
               AND (p.owner_user_id = ?
                    OR p.primary_contact_user_id = ?
                    OR EXISTS (SELECT 1 FROM family_relations fr
                                WHERE fr.profile_id = p.id
                                  AND fr.related_user_id = ?
                                  AND fr.status = 'ACTIVE'
                                  AND EXISTS (SELECT 1 FROM care_authorizations ca
                                      WHERE ca.family_relation_id = fr.id AND ca.revoked_at IS NULL
                                        AND (ca.expires_at IS NULL OR ca.expires_at > NOW()))))
             ORDER BY p.created_at
            """.formatted(COLUMNS), mapper(), userId, userId, userId);
    }

    /** 负责医生视角：资质已通过且医患关系有效的档案 */
    public List<ProfileRow> findAccessibleByDoctor(String userId) {
        return jdbc.query("""
            SELECT %s
              FROM medication_profiles p
              JOIN patient_doctor_relations pdr ON pdr.profile_id = p.id AND pdr.status = 'ACTIVE'
                AND (pdr.start_at IS NULL OR pdr.start_at <= NOW()) AND (pdr.end_at IS NULL OR pdr.end_at > NOW())
              JOIN doctor_profiles dp ON dp.id = pdr.doctor_id AND dp.user_id = ? AND dp.status = 'APPROVED'
                AND (dp.valid_from IS NULL OR dp.valid_from <= CURRENT_DATE) AND (dp.valid_to IS NULL OR dp.valid_to >= CURRENT_DATE)
             WHERE p.status = 'ACTIVE'
             ORDER BY p.created_at
            """.formatted(COLUMNS), mapper(), userId);
    }

    /** 该档案上、该用户仍然有效的照护授权码（已撤销或已过期的都排除） */
    public List<String> activePermissionCodes(String profileId, String userId) {
        return jdbc.queryForList("""
            SELECT ca.permission_code
              FROM care_authorizations ca
              JOIN family_relations fr ON fr.id = ca.family_relation_id
             WHERE fr.profile_id = ? AND fr.related_user_id = ? AND fr.status = 'ACTIVE'
               AND ca.revoked_at IS NULL
               AND (ca.expires_at IS NULL OR ca.expires_at > NOW())
            """, String.class, profileId, userId);
    }

    /** 该用户是否为该档案的负责医生（资质已通过 + 医患关系有效） */
    public boolean isResponsibleDoctor(String profileId, String userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
              FROM patient_doctor_relations pdr
              JOIN doctor_profiles dp ON dp.id = pdr.doctor_id AND dp.user_id = ? AND dp.status = 'APPROVED'
             WHERE pdr.profile_id = ? AND pdr.status = 'ACTIVE'
               AND (pdr.start_at IS NULL OR pdr.start_at <= NOW()) AND (pdr.end_at IS NULL OR pdr.end_at > NOW())
               AND (dp.valid_from IS NULL OR dp.valid_from <= CURRENT_DATE) AND (dp.valid_to IS NULL OR dp.valid_to >= CURRENT_DATE)
            """, Integer.class, userId, profileId);
        return count != null && count > 0;
    }

    public void insert(String id, String ownerUserId, String profileType, String displayName, String birthDate,
                       String medicalHistory, String allergyHistory,
                       String primaryContactUserId, String emergencyContactName, String emergencyContactPhoneMasked,
                       String createdBy, String creationReason) {
        jdbc.update("""
            INSERT INTO medication_profiles
                (id, owner_user_id, profile_type, display_name, birth_date, medical_history, allergy_history,
                 primary_contact_user_id, emergency_contact_name, emergency_contact_phone_masked,
                 created_by, creation_reason, status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'ACTIVE')
            """,
            id, ownerUserId, profileType, displayName, birthDate, medicalHistory, allergyHistory,
            primaryContactUserId, emergencyContactName, emergencyContactPhoneMasked, createdBy, creationReason);
    }

    /**
     * 全量覆盖这六个可编辑字段。
     * 服务层已经做过逐字段比对与权限过滤，这里只落最终值——不做动态 SQL 拼装，减少出错面。
     */
    public void updateEditableFields(String id, String displayName, String birthDate,
                                     String medicalHistory, String allergyHistory,
                                     String emergencyContactName, String emergencyContactPhoneMasked) {
        jdbc.update("""
            UPDATE medication_profiles
               SET display_name = ?, birth_date = ?, medical_history = ?, allergy_history = ?,
                   emergency_contact_name = ?, emergency_contact_phone_masked = ?
             WHERE id = ?
            """, displayName, birthDate, medicalHistory, allergyHistory,
            emergencyContactName, emergencyContactPhoneMasked, id);
    }
}
