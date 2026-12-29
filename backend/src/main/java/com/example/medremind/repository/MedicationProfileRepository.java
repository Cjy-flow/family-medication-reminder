package com.example.medremind.repository;

import com.example.medremind.service.CryptoService;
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
                             String personName,
                             String birthDate, String gender, java.math.BigDecimal heightCm, java.math.BigDecimal weightKg, String dependentRelation,
                             String medicalHistory, String allergyHistory,
                             String primaryContactUserId,
                             String emergencyContactName, String emergencyContactPhoneMasked,
                             String creationReason, String status,
                             /**
                              * 副本来源档案 id。
                              *
                              * 家属把自己代写的「被照护型」档案随照护申请转交给本人后，
                              * 接收人账号里会生成一份本人型副本（原件仍在代写人账号）。
                              * 记下来源，才能在代写人视角判断"这份副本对应的是我自己维护的那份档案"，
                              * 从而不再把同一个人的档案显示成两条。
                              */
                             String sourceProfileId) { }

    private static final String COLUMNS =
        "p.id, p.owner_user_id, p.profile_type, p.display_name, p.person_name, p.birth_date, "
        + "p.gender, p.height_cm, p.weight_kg, p.dependent_relation, "
        + "p.medical_history, p.allergy_history, p.primary_contact_user_id, "
        + "p.emergency_contact_name, p.emergency_contact_phone_masked, p.creation_reason, p.status, "
        + "p.source_profile_id";

    public boolean wasTransferred(String id) {
        return !jdbc.queryForList("SELECT id FROM care_requests WHERE offered_profile_id=? AND status='APPROVED'", id).isEmpty();
    }

    public boolean claimDependent(String id, String sender, String recipient) {
        return jdbc.update("""
            UPDATE medication_profiles SET owner_user_id=?, primary_contact_user_id=?
            WHERE id=? AND status='ACTIVE' AND profile_type='DEPENDENT'
              AND owner_user_id IS NULL AND primary_contact_user_id=?
            """, recipient, recipient, id, sender) == 1;
    }

    private final JdbcTemplate jdbc;
    private final CryptoService crypto;

    public MedicationProfileRepository(JdbcTemplate jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    /**
     * 病史与过敏史属于个人健康信息，入库前加密、读出后解密。
     *
     * 解密放在仓储层而不是展示层：ProfileRow 同时服务于「展示」「逐字段比对」「审计文案」
     * 三条路径，若只在一处解密，另外两处会拿到密文，表现为「什么都没改却提示改了病史」
     * 或审计里出现一串 v1: 乱码。放在这里，上层看到的始终是业务语义上的值。
     */
    private RowMapper<ProfileRow> mapper() {
        return (rs, index) -> new ProfileRow(
            rs.getString("id"),
            rs.getString("owner_user_id"),
            rs.getString("profile_type"),
            rs.getString("display_name"),
            rs.getString("person_name"),
            rs.getString("birth_date"),
            // 性别/身高/家属关系非敏感健康文本，与 display_name 同级：明文读写，不套 crypto.decrypt
            rs.getString("gender"),
            rs.getBigDecimal("height_cm"),
            rs.getBigDecimal("weight_kg"),
            rs.getString("dependent_relation"),
            crypto.decrypt(rs.getString("medical_history")),
            crypto.decrypt(rs.getString("allergy_history")),
            rs.getString("primary_contact_user_id"),
            rs.getString("emergency_contact_name"),
            crypto.decrypt(rs.getString("emergency_contact_phone_masked")),
            rs.getString("creation_reason"),
            rs.getString("status"),
            rs.getString("source_profile_id"));
    }

    public ProfileRow findById(String id) {
        List<ProfileRow> rows = jdbc.query(
            "SELECT " + COLUMNS + " FROM medication_profiles p WHERE p.id = ?", mapper(), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 目标账号是否已有启用中的本人档案。
     * 接收家属代写的档案前必须为空：否则一个账号会出现两份「本人型」，列表和计划归属都会混乱。
     */
    public int countActiveSelfProfiles(String ownerUserId) {
        Integer value = jdbc.queryForObject("""
            SELECT COUNT(*) FROM medication_profiles
             WHERE owner_user_id = ? AND profile_type = 'SELF' AND status = 'ACTIVE'
            """, Integer.class, ownerUserId);
        return value == null ? 0 : value;
    }

    /**
     * 该档案上仍然生效的家属关系数量。
     * 被照护型改本人型前必须为 0：否则原被授权家属会继续看到账号本人的健康信息。
     */
    public int countActiveRelations(String profileId) {
        Integer value = jdbc.queryForObject(
            "SELECT COUNT(*) FROM family_relations WHERE profile_id = ? AND status = 'ACTIVE'",
            Integer.class, profileId);
        return value == null ? 0 : value;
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
                                  AND (EXISTS (SELECT 1 FROM care_authorizations ca
                                      WHERE ca.family_relation_id = fr.id AND ca.revoked_at IS NULL
                                        AND (ca.expires_at IS NULL OR ca.expires_at > NOW())
                                        AND (ca.granted_by IS NULL OR ca.granted_by <> fr.related_user_id))
                                    OR EXISTS (SELECT 1 FROM care_permission_grants g
                                      WHERE g.family_relation_id = fr.id AND g.grantee_user_id = fr.related_user_id
                                        AND g.revoked_at IS NULL
                                        AND (g.expires_at IS NULL OR g.expires_at > NOW())
                                        AND g.granted_by <> fr.related_user_id))))
             ORDER BY p.created_at
            """.formatted(COLUMNS), mapper(), userId, userId, userId);
    }

    /** 该档案上、该用户仍然有效的照护授权码（已撤销或已过期的都排除） */
    public List<String> activePermissionCodes(String profileId, String userId) {
        return jdbc.queryForList("""
            SELECT permission_code FROM (
                SELECT ca.permission_code
                  FROM care_authorizations ca
                  JOIN family_relations fr ON fr.id = ca.family_relation_id
                 WHERE fr.profile_id = ? AND fr.related_user_id = ? AND fr.status = 'ACTIVE'
                   AND ca.permission_code <> 'EDIT_OWN_REMINDER'
                   AND ca.revoked_at IS NULL
                   AND (ca.expires_at IS NULL OR ca.expires_at > NOW())
                   AND (ca.granted_by IS NULL OR ca.granted_by <> fr.related_user_id)
                UNION
                SELECT g.permission_code
                  FROM care_permission_grants g
                  JOIN family_relations fr ON fr.id = g.family_relation_id
                 WHERE fr.profile_id = ? AND fr.related_user_id = ?
                   AND g.grantee_user_id = fr.related_user_id AND fr.status = 'ACTIVE'
                   AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > NOW())
                   AND g.granted_by <> fr.related_user_id
            ) t ORDER BY permission_code
            """, String.class, profileId, userId, profileId, userId);
    }

    public void insert(String id, String ownerUserId, String profileType, String displayName, String personName,
                       String birthDate, String gender, java.math.BigDecimal heightCm, java.math.BigDecimal weightKg, String dependentRelation,
                       String medicalHistory, String allergyHistory,
                       String primaryContactUserId, String emergencyContactName, String emergencyContactPhoneMasked,
                       String createdBy, String creationReason, String sourceProfileId) {
        jdbc.update("""
            INSERT INTO medication_profiles
                (id, owner_user_id, profile_type, display_name, person_name, birth_date, gender, height_cm, weight_kg,
                 dependent_relation, medical_history, allergy_history, primary_contact_user_id,
                 emergency_contact_name, emergency_contact_phone_masked, created_by, creation_reason,
                 source_profile_id, status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ACTIVE')
            """,
            id, ownerUserId, profileType, displayName, personName, birthDate, gender, heightCm, weightKg, dependentRelation,
            crypto.encrypt(medicalHistory), crypto.encrypt(allergyHistory),
            primaryContactUserId, emergencyContactName, crypto.encrypt(emergencyContactPhoneMasked), createdBy, creationReason,
            sourceProfileId);
    }

    /**
     * 软删除档案：置为 ARCHIVED，不物理删除。
     * 服药记录、计划与审计需要保留；提醒调度器只认 status='ACTIVE'，归档后自然不再触发。
     */
    public void archive(String id) {
        jdbc.update("UPDATE medication_profiles SET status = 'ARCHIVED' WHERE id = ? AND status = 'ACTIVE'", id);
    }

    /**
     * 档案类型变更时同步迁移归属：
     * - 本人型：owner_user_id = 操作人；
     * - 被照护型：owner_user_id = NULL，primary_contact_user_id = 操作人。
     */
    public void updateTypeAndOwnership(String id, String profileType, String ownerUserId, String primaryContactUserId) {
        jdbc.update("""
            UPDATE medication_profiles
               SET profile_type = ?, owner_user_id = ?, primary_contact_user_id = ?
             WHERE id = ?
            """, profileType, ownerUserId, primaryContactUserId, id);
    }

    /**
     * 全量覆盖这十个可编辑字段。
     * 服务层已经做过逐字段比对与权限过滤，这里只落最终值——不做动态 SQL 拼装，减少出错面。
     */
    public void updateEditableFields(String id, String displayName, String personName, String birthDate,
                                     String gender, java.math.BigDecimal heightCm, java.math.BigDecimal weightKg, String dependentRelation,
                                     String medicalHistory, String allergyHistory,
                                     String emergencyContactName, String emergencyContactPhoneMasked) {
        jdbc.update("""
            UPDATE medication_profiles
               SET display_name = ?, person_name = ?, birth_date = ?, gender = ?, height_cm = ?, weight_kg = ?,
                   dependent_relation = ?, medical_history = ?, allergy_history = ?,
                   emergency_contact_name = ?, emergency_contact_phone_masked = ?
             WHERE id = ?
            """, displayName, personName, birthDate, gender, heightCm, weightKg, dependentRelation,
            crypto.encrypt(medicalHistory), crypto.encrypt(allergyHistory),
            emergencyContactName, crypto.encrypt(emergencyContactPhoneMasked), id);
    }
}
