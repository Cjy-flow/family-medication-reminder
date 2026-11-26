package com.example.medremind.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 医生资质自助申请的数据访问层。
 *
 * 与管理端的 AdminRepository 分开：这里只服务"申请人看自己的资质"，
 * 不提供任何跨账号查询，避免这个类日后长成"谁都能读全部医生"的入口。
 */
@Repository
public class DoctorRepository {

    private final JdbcTemplate jdbc;

    public DoctorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 医生资料行。
     *
     * reviewComment 取最近一次通过/驳回的意见：被驳回的人需要知道为什么，
     * 而不是只看到一个 REJECTED 状态反复重提。
     */
    public record DoctorRow(
        String id, String userId, String realName, String department, String title,
        String credentialNumberMasked, String applyRole, String status,
        String validFrom, String validTo, String reviewComment, long version) { }

    public record InstitutionRow(String id, String name, String institutionCode, String institutionType) { }

    public record BindingRow(
        String id, String institutionId, String institutionName, boolean primary, String status) { }

    /**
     * 申请人的资质资料。
     *
     * review_comment 只在"这一份申请已经有结论"时返回：
     * 被驳回后重新提交会复用同一行资料，若不做状态判断，
     * 新的待审申请会带着上一次的驳回理由，申请人会以为自己又被否了。
     */
    private static final String PROFILE_SELECT = """
        SELECT d.id, d.user_id, d.real_name, d.department, d.title, d.credential_number_masked,
               d.applied_role, d.status, d.valid_from, d.valid_to, d.version,
               CASE WHEN d.status = 'PENDING' THEN NULL ELSE
                 (SELECT r.comment FROM doctor_credential_reviews r
                   WHERE r.doctor_id = d.id AND r.action IN ('APPROVED','REJECTED')
                   ORDER BY r.created_at DESC LIMIT 1)
               END AS review_comment
          FROM doctor_profiles d
        """;

    private static final RowMapper<DoctorRow> PROFILE_MAPPER = (rs, rowNum) -> new DoctorRow(
        rs.getString("id"),
        rs.getString("user_id"),
        rs.getString("real_name"),
        rs.getString("department"),
        rs.getString("title"),
        rs.getString("credential_number_masked"),
        rs.getString("applied_role"),
        rs.getString("status"),
        date(rs.getDate("valid_from")),
        date(rs.getDate("valid_to")),
        rs.getString("review_comment"),
        rs.getLong("version"));

    public Optional<DoctorRow> findProfile(String userId) {
        return jdbc.query(PROFILE_SELECT + " WHERE d.user_id = ?", PROFILE_MAPPER, userId)
            .stream().findFirst();
    }

    public List<BindingRow> findBindings(String doctorId) {
        return jdbc.query("""
            SELECT b.id, b.institution_id, i.name, b.is_primary, b.status
              FROM doctor_institution_bindings b
              JOIN medical_institutions i ON i.id = b.institution_id
             WHERE b.doctor_id = ?
             ORDER BY b.is_primary DESC, b.created_at
            """, (rs, rowNum) -> new BindingRow(
                rs.getString("id"),
                rs.getString("institution_id"),
                rs.getString("name"),
                rs.getBoolean("is_primary"),
                rs.getString("status")), doctorId);
    }

    /** 供申请页拉取可选的执业机构：只列出启用中的机构 */
    public List<InstitutionRow> listActiveInstitutions() {
        return jdbc.query("""
            SELECT id, name, institution_code, institution_type FROM medical_institutions
             WHERE status = 'ACTIVE'
             ORDER BY institution_code
            """, (rs, rowNum) -> new InstitutionRow(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("institution_code"), rs.getString("institution_type")));
    }

    public Optional<String> findInstitutionIdByName(String name) {
        return jdbc.query("""
            SELECT id FROM medical_institutions WHERE name = ? AND status = 'ACTIVE'
             ORDER BY created_at LIMIT 1
            """, (rs, rowNum) -> rs.getString("id"), name).stream().findFirst();
    }

    /**
     * 写入资质资料。
     *
     * 完整证号与掩码同时落库：掩码给申请人自己看，完整值只在管理端接口出现。
     */
    public void insertProfile(String userId, String realName, String department, String title,
                              String credentialNumber, String credentialNumberMasked, String applyRole) {
        jdbc.update("""
            INSERT INTO doctor_profiles
                (id, user_id, real_name, department, title, credential_number, credential_number_masked,
                 applied_role, status, version, created_at, updated_at)
            VALUES (?,?,?,?,?,?,?,?,'PENDING',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
            """, UUID.randomUUID().toString(), userId, realName, department, title,
            credentialNumber, credentialNumberMasked, applyRole);
    }

    /**
     * 重新提交。
     *
     * 一并清空有效期：状态回到 PENDING 后，旧的有效期继续挂着会让页面同时显示
     * "待审核"和一段尚未失效的日期，读者无法判断这一刻到底能不能开医嘱。
     */
    public void updateProfile(String doctorId, String realName, String department, String title,
                              String credentialNumber, String credentialNumberMasked, String applyRole) {
        jdbc.update("""
            UPDATE doctor_profiles
               SET real_name = ?, department = ?, title = ?, credential_number = ?,
                   credential_number_masked = ?, applied_role = ?, status = 'PENDING',
                   valid_from = NULL, valid_to = NULL,
                   version = version + 1, updated_at = CURRENT_TIMESTAMP
             WHERE id = ?
            """, realName, department, title, credentialNumber, credentialNumberMasked, applyRole, doctorId);
    }

    /**
     * 换掉主执业机构。
     *
     * 先删同一机构的旧行再删主绑定：唯一键是 (doctor_id, institution_id)，
     * 顺序反过来会在"重新绑定同一家"时撞唯一键。
     */
    public void replacePrimaryBinding(String doctorId, String institutionId) {
        jdbc.update("DELETE FROM doctor_institution_bindings WHERE doctor_id = ?", doctorId);
        jdbc.update("""
            INSERT INTO doctor_institution_bindings
                (id, doctor_id, institution_id, is_primary, status, created_at)
            VALUES (?,?,?,TRUE,'PENDING',CURRENT_TIMESTAMP)
            """, UUID.randomUUID().toString(), doctorId, institutionId);
    }

    /**
     * 提交流水。
     *
     * reviewer_id 在库里是 NOT NULL，这里记提交人本人；真正的审核人由后续的
     * APPROVED / REJECTED 行体现（与 V7 种子数据的约定一致）。
     */
    public void insertSubmission(String doctorId, String applicantId) {
        jdbc.update("""
            INSERT INTO doctor_credential_reviews (id, doctor_id, reviewer_id, action, comment, created_at)
            VALUES (?,?,?,'SUBMITTED',NULL,CURRENT_TIMESTAMP)
            """, UUID.randomUUID().toString(), doctorId, applicantId);
    }

    private static String date(Date value) {
        return value == null ? null : value.toLocalDate().toString();
    }
}
