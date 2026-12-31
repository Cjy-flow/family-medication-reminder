package com.example.medremind.service;

import com.example.medremind.domain.SystemActor;
import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 注销账号 = 物理删除这个账号及其个人数据，但不得破坏已交接给别人的档案与服药事实。
 *
 * 保护规则：
 * 1. 账号只要仍有 ACTIVE 照护关系（无论是照护人还是被照护人），一律拒绝注销；
 *    前端预检会列出全部关系与解除入口，后端删除前再次校验，不能只靠前端隐藏按钮。
 * 2. 只删除该账号真正拥有（或代管且无其他所有者）的档案及其计划；按 created_by
 *    "顺手"抓到别人的档案一律不删。
 * 3. 已交接档案、计划、任务、服药记录、档案药品资料以及已接收的计划来源保留；
 *    原创建人的外键引用改挂系统账号（SystemActor.USER_ID），不把交接数据变成孤儿或误删。
 * 4. 与账号有关的历史照护关系若已解除（非 ACTIVE），可随账号清理，但档案/计划/历史不动。
 */
@Service
public class AccountDeletionService {

    private final JdbcTemplate jdbc;

    public AccountDeletionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 注销预检：列出尚未解除的全部照护关系及解除入口所需信息 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> activeCareRelations(String userId) {
        return jdbc.query("""
            SELECT r.id AS `relationId`, r.profile_id AS `profileId`,
                   pr.display_name AS `profileName`, pr.person_name AS `profilePersonName`,
                   CASE WHEN r.related_user_id = ? THEN 'CAREGIVER' ELSE 'CARED' END AS `myRole`,
                   CASE WHEN r.related_user_id = ? THEN COALESCE(pr.person_name, pr.display_name)
                        ELSE u.display_name END AS `otherPartyName`,
                   r.related_user_id AS `relatedUserId`,
                   CASE WHEN r.related_user_id <> ? THEN r.related_user_id ELSE NULL END AS `contactUserId`
              FROM family_relations r
              JOIN medication_profiles pr ON pr.id = r.profile_id
              JOIN users u ON u.id = r.related_user_id
             WHERE r.status = 'ACTIVE'
               AND (r.related_user_id = ? OR pr.owner_user_id = ? OR pr.primary_contact_user_id = ?)
             ORDER BY r.confirmed_at, r.id
            """, (rs, index) -> Map.ofEntries(
                Map.entry("relationId", rs.getString("relationId")),
                Map.entry("profileId", rs.getString("profileId")),
                Map.entry("profileName", rs.getString("profileName") == null ? "用药档案" : rs.getString("profileName")),
                Map.entry("profilePersonName", rs.getString("profilePersonName") == null ? "" : rs.getString("profilePersonName")),
                Map.entry("myRole", rs.getString("myRole")),
                Map.entry("otherPartyName", rs.getString("otherPartyName") == null ? "对方" : rs.getString("otherPartyName")),
                Map.entry("relatedUserId", rs.getString("relatedUserId")),
                Map.entry("contactUserId", rs.getString("contactUserId") == null ? "" : rs.getString("contactUserId")),
                Map.entry("revokeUrl", "/api/v1/family/relations/" + rs.getString("relationId"))
            ), userId, userId, userId, userId, userId, userId);
    }

    public Map<String, Object> closurePreflight(User user) {
        List<Map<String, Object>> relations = activeCareRelations(user.getId());
        List<String> blockers = findAuthoredSharedRecords(user.getId());
        boolean canClose = relations.isEmpty() && blockers.isEmpty();
        String message = !relations.isEmpty()
            ? "你仍有 " + relations.size() + " 段尚未解除的照护关系，请先全部解除后再注销账号。"
            : !blockers.isEmpty()
                ? "该账号经手过公共数据（" + String.join("、", blockers) + "），暂不能直接注销，请联系管理员。"
                : "注销前请确认已备份个人数据，注销后账号及个人档案无法恢复。";
        return Map.of(
            "canCloseAccount", canClose,
            "activeRelations", relations,
            "activeRelationCount", relations.size(),
            "sharedRecordBlockers", blockers,
            "passwordSet", user.isPasswordSet(),
            "message", message
        );
    }

    /**
     * 删除账号。整个清理在一个事务里：删到一半失败会整体回滚。
     */
    @Transactional
    public void deleteAccount(User target) {
        String userId = target.getId();
        if (SystemActor.USER_ID.equals(userId)) {
            throw new BusinessException("SYSTEM_ACCOUNT_IMMUTABLE", "系统账号不可注销", HttpStatus.CONFLICT);
        }

        // 关键：后端再次校验所有有效照护关系，双方均不得在关系存续时注销账号
        List<Map<String, Object>> activeRelations = activeCareRelations(userId);
        if (!activeRelations.isEmpty()) {
            throw new BusinessException("ACCOUNT_HAS_ACTIVE_CARE_RELATIONS",
                "你仍有 " + activeRelations.size() + " 段尚未解除的照护关系，请先全部解除后再注销账号。",
                HttpStatus.CONFLICT);
        }

        List<String> blockers = findAuthoredSharedRecords(userId);
        if (!blockers.isEmpty()) {
            throw new BusinessException("ACCOUNT_HAS_SHARED_RECORDS",
                "该账号经手过公共数据（" + String.join("、", blockers) + "），不能直接删除。"
                    + "请保留为已停用，或先由管理员处理这些记录。",
                HttpStatus.CONFLICT);
        }

        /*
         * 只把真正属于该账号的档案视为「随账号删除」：
         * - owner_user_id = 自己；
         * - 或历史代管的被照护型档案：owner 为空且 primary_contact = 自己。
         * 不再因为 created_by 是本人就删除已经交接给别人的档案。
         */
        List<String> profiles = jdbc.queryForList("""
            SELECT id FROM medication_profiles
             WHERE owner_user_id = ? OR (owner_user_id IS NULL AND primary_contact_user_id = ?)
            """, String.class, userId, userId);
        List<String> plans = profiles.isEmpty() ? List.of() : jdbc.queryForList(
            "SELECT id FROM medication_plans WHERE profile_id IN (" + marks(profiles.size()) + ")",
            String.class, profiles.toArray());

        String sys = SystemActor.USER_ID;

        // 1) 已交接数据保留：原创建人/经手人的引用改挂系统账号，而不是删除数据
        jdbc.update("UPDATE plan_invitations SET provider_user_id=? WHERE provider_user_id=? AND accepted_by IS NOT NULL",
            sys, userId);
        // 被已接收邀请引用的来源草稿必须保留，否则 plan_invitations.source_id 外键断裂
        jdbc.update("""
            UPDATE plan_imports SET owner_id=?
             WHERE owner_id=? AND id IN (SELECT source_id FROM plan_invitations WHERE source_id IS NOT NULL)
            """, sys, userId);
        jdbc.update("UPDATE plan_origins SET provided_by=? WHERE provided_by=?", sys, userId);
        if (!profiles.isEmpty()) {
            jdbc.update("UPDATE plan_invitations SET target_profile_id=NULL WHERE target_profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("UPDATE care_requests SET profile_id=NULL WHERE profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("UPDATE care_requests SET offered_profile_id=NULL WHERE offered_profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("UPDATE profile_medicines SET created_by=? WHERE created_by=? AND profile_id NOT IN ("
                + marks(profiles.size()) + ")", concat3(sys, userId, profiles));
            jdbc.update("UPDATE medication_profiles SET created_by=? WHERE created_by=? AND id NOT IN ("
                + marks(profiles.size()) + ")", concat3(sys, userId, profiles));
            jdbc.update("UPDATE medication_profiles SET primary_contact_user_id=owner_user_id "
                + "WHERE primary_contact_user_id=? AND owner_user_id IS NOT NULL AND owner_user_id<>?",
                userId, userId);
            jdbc.update("UPDATE medication_profiles SET source_profile_id=NULL WHERE source_profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
        } else {
            jdbc.update("UPDATE profile_medicines SET created_by=? WHERE created_by=?", sys, userId);
            jdbc.update("UPDATE medication_profiles SET created_by=? WHERE created_by=?", sys, userId);
            jdbc.update("UPDATE medication_profiles SET primary_contact_user_id=owner_user_id "
                + "WHERE primary_contact_user_id=? AND owner_user_id IS NOT NULL AND owner_user_id<>?",
                userId, userId);
        }
        if (plans.isEmpty()) {
            jdbc.update("UPDATE medication_plans SET created_by=? WHERE created_by=?", sys, userId);
        } else {
            jdbc.update("UPDATE medication_plans SET created_by=? WHERE created_by=? AND id NOT IN ("
                + marks(plans.size()) + ")", concat3(sys, userId, plans));
        }

        // 2) 该账号照护申请中的身份引用改挂系统账号，保留申请历史不因注销撞外键
        jdbc.update("""
            UPDATE care_requests
               SET requester_id = CASE WHEN requester_id=? THEN ? ELSE requester_id END,
                   target_user_id = CASE WHEN target_user_id=? THEN ? ELSE target_user_id END
             WHERE requester_id=? OR target_user_id=?
            """, userId, sys, userId, sys, userId, userId);
        jdbc.update("UPDATE care_requests SET relation_id=NULL WHERE relation_id IN "
            + "(SELECT id FROM family_relations WHERE related_user_id=? OR confirmed_by=? OR profile_id IN ("
            + (profiles.isEmpty() ? "''" : marks(profiles.size())) + "))",
            profiles.isEmpty() ? new Object[]{userId, userId} : concat3(userId, userId, profiles));

        // 3) 已解除的历史照护关系可清理；有效关系已在上方被硬拦住
        jdbc.update("DELETE FROM care_permission_grants WHERE family_relation_id IN "
            + "(SELECT id FROM family_relations WHERE related_user_id=? OR confirmed_by=?"
            + (profiles.isEmpty() ? "" : " OR profile_id IN (" + marks(profiles.size()) + ")") + ")",
            profiles.isEmpty() ? new Object[]{userId, userId} : concat3(userId, userId, profiles));
        jdbc.update("DELETE FROM care_authorizations WHERE family_relation_id IN "
            + "(SELECT id FROM family_relations WHERE related_user_id=? OR confirmed_by=?"
            + (profiles.isEmpty() ? "" : " OR profile_id IN (" + marks(profiles.size()) + ")") + ")",
            profiles.isEmpty() ? new Object[]{userId, userId} : concat3(userId, userId, profiles));
        jdbc.update("DELETE FROM family_relations WHERE related_user_id=? OR confirmed_by=?"
            + (profiles.isEmpty() ? "" : " OR profile_id IN (" + marks(profiles.size()) + ")"),
            profiles.isEmpty() ? new Object[]{userId, userId} : concat3(userId, userId, profiles));
        // 其他档案上由该账号授出的历史授权行保留，授权人改挂系统账号
        jdbc.update("UPDATE care_authorizations SET granted_by=? WHERE granted_by=?", sys, userId);
        jdbc.update("UPDATE care_permission_grants SET granted_by=? WHERE granted_by=?", sys, userId);

        // 4) 照护自己名下档案/计划的个人数据清理
        jdbc.update("DELETE FROM reminder_deliveries WHERE user_id=?", userId);
        jdbc.update("DELETE FROM user_reminder_channels WHERE user_id=?", userId);
        // 统一覆盖本人和管理员执行的注销，保留同意审计记录，不让旧申请绑定新账号。
        jdbc.update("""
            UPDATE guardian_consents SET active_key=NULL,state='WITHDRAWN',withdrawn_at=CURRENT_TIMESTAMP
            WHERE (guardian_id=? OR child_id=?) AND active_key IS NOT NULL
            """,userId,userId);
        jdbc.update("DELETE FROM phone_verification_events WHERE user_id=?", userId);
        jdbc.update("DELETE FROM sms_verification_codes WHERE user_id=?", userId);
        if (!plans.isEmpty()) {
            jdbc.update("DELETE FROM reminder_deliveries WHERE task_id IN (SELECT id FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + "))", plans.toArray());
            jdbc.update("DELETE FROM plan_origins WHERE plan_id IN (" + marks(plans.size()) + ")", plans.toArray());
        }
        // 未接收的家庭计划码属于个人草稿；已接收的已在第 1 步改挂系统账号并保留
        jdbc.update("DELETE FROM plan_invitations WHERE provider_user_id=? AND accepted_by IS NULL", userId);
        if (!profiles.isEmpty()) jdbc.update("UPDATE plan_imports SET profile_id=NULL WHERE profile_id IN (" + marks(profiles.size()) + ")", profiles.toArray());
        // 已被保留来源引用并改挂系统账号的 plan_imports 不在 owner_id=user 范围内
        jdbc.update("DELETE FROM plan_imports WHERE owner_id=?", userId);

        // 问答数据：引用 → 消息 → 图片 → 对话
        jdbc.update("DELETE FROM ai_citations WHERE ai_message_id IN ("
            + "SELECT id FROM ai_messages WHERE conversation_id IN ("
            + "SELECT id FROM ai_conversations WHERE requester_id = ?))", userId);
        jdbc.update("DELETE FROM ai_messages WHERE conversation_id IN ("
            + "SELECT id FROM ai_conversations WHERE requester_id = ?)", userId);
        jdbc.update("DELETE FROM ai_images WHERE owner_id = ?", userId);
        jdbc.update("DELETE FROM ai_conversations WHERE requester_id = ?", userId);

        // 只删除随账号删除的计划及其剂次；保留已交接计划及其历史
        if (!plans.isEmpty()) {
            jdbc.update("DELETE FROM medication_records WHERE reminder_task_id IN ("
                + "SELECT id FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + "))", plans.toArray());
            jdbc.update("UPDATE reminder_tasks SET source_task_id = NULL WHERE plan_id IN ("
                + marks(plans.size()) + ")", plans.toArray());
            jdbc.update("DELETE FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + ")", plans.toArray());
            jdbc.update("DELETE FROM medication_plans WHERE id IN (" + marks(plans.size()) + ")", plans.toArray());
        }
        // 已交接档案上的服药记录保留：操作人引用改挂系统账号，不按 actor_id 整批删除
        jdbc.update("UPDATE medication_records SET actor_id=? WHERE actor_id=?", sys, userId);
        jdbc.update("DELETE FROM medicines WHERE created_by=? AND status='DRAFT' AND NOT EXISTS (SELECT 1 FROM medication_plans p WHERE p.medicine_id=medicines.id)", userId);

        // 5) 档案本身及外围数据
        if (!profiles.isEmpty()) {
            jdbc.update("DELETE FROM profile_medicines WHERE profile_id IN (" + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("DELETE FROM alarm_actions WHERE alarm_id IN (SELECT id FROM security_alarms WHERE target_profile_id IN ("
                + marks(profiles.size()) + "))", profiles.toArray());
            jdbc.update("DELETE FROM security_alarms WHERE target_profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
            jdbc.update("DELETE FROM ai_conversations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
            jdbc.update("DELETE FROM family_invitations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
        }
        jdbc.update("DELETE FROM security_alarms WHERE trigger_user_id = ?", userId);
        jdbc.update("DELETE FROM family_invitations WHERE inviter_id = ? OR invitee_id = ?", userId, userId);
        jdbc.update("UPDATE family_invitations SET invitee_id = NULL WHERE invitee_id = ?", userId);

        if (!profiles.isEmpty()) {
            jdbc.update("UPDATE users SET current_profile_id = NULL WHERE current_profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("DELETE FROM medication_profiles WHERE id IN (" + marks(profiles.size()) + ")", profiles.toArray());
        }

        // 6) 账号自身的凭据与轨迹
        jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM login_logs WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", userId);
        jdbc.update("UPDATE user_roles SET granted_by = NULL WHERE granted_by = ?", userId);
        jdbc.update("DELETE FROM password_reset_requests WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM user_notifications WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM reminder_alerts WHERE user_id = ?", userId);
        jdbc.update("UPDATE password_reset_requests SET handled_by = NULL WHERE handled_by = ?", userId);
        jdbc.update("UPDATE audit_logs SET actor_id = NULL WHERE actor_id = ?", userId);

        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    public boolean hasSharedRecords(String userId) { return !findAuthoredSharedRecords(userId).isEmpty(); }

    /**
     * 公共数据阻断项：这些行是大家共同依赖的目录/审核数据，操作人列非空且不宜改挂，
     * 宁可保留停用账号，也不破坏公共数据。
     * 已交接的亲友计划来源、他人档案的用药来源不在此列——它们属于已交接数据，
     * 按本服务第 1 步改挂系统账号并完整保留。
     */
    private List<String> findAuthoredSharedRecords(String userId) {
        List<String> blockers = new ArrayList<>();
        check(blockers, "药品目录", "SELECT COUNT(*) FROM medicines WHERE created_by = ? AND COALESCE(status,'PUBLISHED')<>'DRAFT'", userId);
        check(blockers, "药品分类", "SELECT COUNT(*) FROM medicine_categories WHERE created_by = ?", userId);
        check(blockers, "分类版本", "SELECT COUNT(*) FROM medicine_category_versions WHERE created_by = ?", userId);
        check(blockers, "说明书审核", "SELECT COUNT(*) FROM medicine_leaflets WHERE reviewed_by = ?", userId);
        check(blockers, "特殊药品目录维护数据", "SELECT COUNT(*) FROM special_medicine_catalog WHERE maintained_by = ?", userId);
        check(blockers, "告警处置记录", "SELECT COUNT(*) FROM alarm_actions WHERE operator_id = ?", userId);
        return blockers;
    }

    private void check(List<String> blockers, String label, String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        if (count != null && count > 0) blockers.add(label);
    }

    private static String marks(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static Object[] concat(Object first, List<String> rest) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all.toArray();
    }

    private static Object[] concat3(Object first, Object second, List<String> rest) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.add(second);
        all.addAll(rest);
        return all.toArray();
    }
}