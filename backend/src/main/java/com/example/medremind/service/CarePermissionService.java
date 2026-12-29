package com.example.medremind.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 照护权限的统一判定来源。
 *
 * 规则：
 * - 档案存在 ACTIVE 照护关系时，被照护人默认不能做结构性修改；
 * - 照护人必须取得被照护人逐项授权（旧码在 care_authorizations，新结构化权限码在
 *   care_permission_grants），照护人自己写入的授权一律不生效；
 * - 被照护人若要自行修改某一项，必须由该档案的每一位照护人分别明确授权，
 *   按项判断、按项撤销，不能自动扩大；
 * - 正常服药操作（CONFIRM_MEDICATION）不属于结构性修改。
 */
@Service
public class CarePermissionService {

    /** 旧版 care_authorizations CHECK 允许的权限码 */
    public static final List<String> LEGACY_CODES = List.of(
        "VIEW_PROFILE", "VIEW_REMINDERS", "ADD_OTC_REMINDER", "EDIT_OWN_REMINDER",
        "DELETE_OWN_REMINDER", "CONFIRM_MEDICATION", "VIEW_MEDICATION_RECORDS", "MANAGE_EMERGENCY_CONTACT");

    /** 本次新增的结构性权限码，逐项独立 */
    public static final List<String> GRANULAR_CODES = List.of(
        "EDIT_PROFILE_INFO", "MANAGE_PROFILE_MEDICINES", "EDIT_PLAN_MEDICINE",
        "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS");

    /** 照护人可持有的权限码（旧 EDIT_OWN_REMINDER 仅作兼容输入，不再作为实际能力判断） */
    public static final List<String> CAREGIVER_CODES = List.of(
        "VIEW_PROFILE", "VIEW_REMINDERS", "ADD_OTC_REMINDER", "DELETE_OWN_REMINDER",
        "CONFIRM_MEDICATION", "VIEW_MEDICATION_RECORDS", "MANAGE_EMERGENCY_CONTACT",
        "EDIT_PROFILE_INFO", "MANAGE_PROFILE_MEDICINES", "EDIT_PLAN_MEDICINE",
        "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS");

    /** 可被照护人逐项开放给照护人的管理权限（可写进新表） */
    public static final List<String> GRANTABLE_TO_CAREGIVER = List.of(
        "ADD_OTC_REMINDER", "DELETE_OWN_REMINDER", "MANAGE_EMERGENCY_CONTACT",
        "EDIT_PROFILE_INFO", "MANAGE_PROFILE_MEDICINES", "EDIT_PLAN_MEDICINE",
        "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS");

    public static final Set<String> LEGACY_TOGGLE_CODES = Set.of(
        "ADD_OTC_REMINDER", "DELETE_OWN_REMINDER", "CONFIRM_MEDICATION", "MANAGE_EMERGENCY_CONTACT");

    /** 照护关系存续期间，被照护人默认受限、照护人须逐项获授权的结构性修改 */
    public static final Set<String> STRUCTURAL_CODES = Set.of(
        "EDIT_PROFILE_INFO", "MANAGE_PROFILE_MEDICINES", "EDIT_PLAN_MEDICINE",
        "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS",
        "ADD_OTC_REMINDER", "DELETE_OWN_REMINDER", "MANAGE_EMERGENCY_CONTACT");

    /** 照护人可逐项允许被照护人自行修改的权限项 */
    public static final List<String> SELF_EDIT_CODES = List.of(
        "EDIT_PROFILE_INFO", "MANAGE_PROFILE_MEDICINES", "EDIT_PLAN_MEDICINE",
        "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS",
        "ADD_OTC_REMINDER", "DELETE_OWN_REMINDER", "MANAGE_EMERGENCY_CONTACT");

    /** 旧 EDIT_OWN_REMINDER 授权兼容扩展为三项结构化权限，避免历史数据升级后突然失效 */
    public static final List<String> LEGACY_EDIT_EXPANSION = List.of(
        "EDIT_PLAN_MEDICINE", "EDIT_PLAN_SCHEDULE", "MANAGE_REMINDER_SETTINGS");

    private final JdbcTemplate jdbc;

    public CarePermissionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isCareManaged(String profileId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM family_relations WHERE profile_id=? AND status='ACTIVE'",
            Integer.class, profileId);
        return count != null && count > 0;
    }

    public List<String> activeCaregiverNames(String profileId) {
        return jdbc.queryForList("""
            SELECT u.display_name FROM family_relations r JOIN users u ON u.id=r.related_user_id
             WHERE r.profile_id=? AND r.status='ACTIVE' ORDER BY r.confirmed_at, u.display_name
            """, String.class, profileId);
    }

    public boolean isCaregiverForProfile(String profileId, String userId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM family_relations WHERE profile_id=? AND related_user_id=? AND status='ACTIVE'",
            Integer.class, profileId, userId);
        return count != null && count > 0;
    }

    /**
     * 照护人是否通过合法授权持有某项权限。
     * 旧表里由照护人自己写入（granted_by = related_user_id）的旧自授权会被忽略；
     * 授权人列为空的历史测试/迁移行按旧合法授权处理。新表严格要求授权人不是照护人本人。
     */
    public boolean hasCaregiverPermission(String profileId, String userId, String code) {
        if (profileId == null || userId == null || code == null) return false;
        Integer legacy = jdbc.queryForObject("""
            SELECT COUNT(*) FROM family_relations r
              JOIN care_authorizations a ON a.family_relation_id=r.id
             WHERE r.profile_id=? AND r.related_user_id=? AND r.status='ACTIVE'
               AND a.permission_code=? AND a.revoked_at IS NULL
               AND (a.expires_at IS NULL OR a.expires_at > CURRENT_TIMESTAMP)
               AND (a.granted_by IS NULL OR a.granted_by <> r.related_user_id)
            """, Integer.class, profileId, userId, code);
        if (legacy != null && legacy > 0) return true;
        Integer granular = jdbc.queryForObject("""
            SELECT COUNT(*) FROM family_relations r
              JOIN care_permission_grants g ON g.family_relation_id=r.id
             WHERE r.profile_id=? AND r.related_user_id=? AND g.grantee_user_id=r.related_user_id
               AND g.permission_code=? AND g.revoked_at IS NULL
               AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP)
               AND g.granted_by <> r.related_user_id
            """, Integer.class, profileId, userId, code);
        return granular != null && granular > 0;
    }

    /**
     * 被照护人是否在照护管理期间取得全体现有照护人对其自行修改该项的明确授权。
     * 没有生效照护关系时不受此限制。
     */
    public boolean hasOwnerException(String profileId, String ownerUserId, String code) {
        Integer relations = jdbc.queryForObject(
            "SELECT COUNT(*) FROM family_relations WHERE profile_id=? AND status='ACTIVE'",
            Integer.class, profileId);
        if (relations == null || relations == 0) return true;
        Integer missing = jdbc.queryForObject("""
            SELECT COUNT(*) FROM family_relations r
             WHERE r.profile_id=? AND r.status='ACTIVE'
               AND NOT EXISTS (
                 SELECT 1 FROM care_permission_grants g
                  WHERE g.family_relation_id=r.id AND g.grantee_user_id=?
                    AND g.permission_code=? AND g.granted_by=r.related_user_id
                    AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP)
               )
            """, Integer.class, profileId, ownerUserId, code);
        return missing != null && missing == 0;
    }

    public List<String> ownerExceptionCodes(String profileId, String ownerUserId) {
        return jdbc.queryForList("""
            SELECT DISTINCT g.permission_code FROM care_permission_grants g
              JOIN family_relations r ON r.id=g.family_relation_id
             WHERE r.profile_id=? AND r.status='ACTIVE' AND g.grantee_user_id=?
               AND g.granted_by=r.related_user_id AND g.revoked_at IS NULL
               AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP)
             ORDER BY g.permission_code
            """, String.class, profileId, ownerUserId);
    }

    /** 照护人当前有效的权限码集合：过滤旧自授权与废弃的 EDIT_OWN_REMINDER */
    public List<String> activeCaregiverCodes(String profileId, String userId) {
        List<String> codes = new ArrayList<>(jdbc.queryForList("""
            SELECT DISTINCT a.permission_code FROM family_relations r
              JOIN care_authorizations a ON a.family_relation_id=r.id
             WHERE r.profile_id=? AND r.related_user_id=? AND r.status='ACTIVE'
               AND a.permission_code<>'EDIT_OWN_REMINDER' AND a.revoked_at IS NULL
               AND (a.expires_at IS NULL OR a.expires_at > CURRENT_TIMESTAMP)
               AND (a.granted_by IS NULL OR a.granted_by <> r.related_user_id)
             ORDER BY a.permission_code
            """, String.class, profileId, userId));
        List<String> granular = jdbc.queryForList("""
            SELECT DISTINCT g.permission_code FROM family_relations r
              JOIN care_permission_grants g ON g.family_relation_id=r.id
             WHERE r.profile_id=? AND r.related_user_id=? AND g.grantee_user_id=r.related_user_id
               AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP)
               AND g.granted_by <> r.related_user_id
             ORDER BY g.permission_code
            """, String.class, profileId, userId);
        for (String code : granular) if (!codes.contains(code)) codes.add(code);
        codes.sort(String::compareTo);
        return codes;
    }

    public static boolean isStructural(String code) {
        return STRUCTURAL_CODES.contains(code);
    }
}