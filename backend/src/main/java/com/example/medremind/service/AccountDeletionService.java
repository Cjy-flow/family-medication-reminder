package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 注销账号 = 物理删除这个账号及其个人数据。
 *
 * 为什么不能一句 DELETE FROM users 了事：这张表被 30 多个外键引用
 * （角色、令牌、登录日志、用药档案、提醒计划、问答会话、家庭关系、审计……）。
 * 直接删会被约束拦住；先关掉外键检查再删，则会留下指向不存在账号的孤儿行，
 * 以后任何联表查询都会莫名少数据。
 *
 * 所以这里按依赖顺序清理，并把引用分成两类处理：
 * 1. 这个账号自己的东西（档案、计划、记录、令牌、日志、关系、申请）——删掉；
 * 2. 别人也要看的记录里"由他经手"的痕迹（审计、处置记录上的操作人）——
 *    能置空的置空，不能置空且属于公共数据的，宁可拒绝删除，也不破坏这些记录。
 *
 * 删除后用户名立刻可被重新注册：users.username 上的唯一索引不再被占用。
 */
@Service
public class AccountDeletionService {

    private final JdbcTemplate jdbc;

    public AccountDeletionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 删除账号。
     *
     * 整个清理在一个事务里：删到一半失败会整体回滚，
     * 不会出现"档案删了、账号还在"这种更要命的状态。
     */
    @Transactional
    public void deleteAccount(User target) {
        String userId = target.getId();

        List<String> blockers = findAuthoredSharedRecords(userId);
        if (!blockers.isEmpty()) {
            throw new BusinessException("ACCOUNT_HAS_SHARED_RECORDS",
                "该账号经手过公共数据（" + String.join("、", blockers) + "），不能直接删除。"
                    + "请保留为已停用，或先由管理员处理这些记录。",
                HttpStatus.CONFLICT);
        }

        // 先把这个账号"拥有/代管"的档案、医生资料、处方 id 抓出来，
        // 后面每一步都按这批 id 删——中途不再用子查询，避免边删边查导致漏删
        List<String> profiles = jdbc.queryForList("""
            SELECT id FROM medication_profiles
            WHERE owner_user_id = ? OR created_by = ? OR primary_contact_user_id = ?
            """, String.class, userId, userId, userId);
        List<String> doctors = jdbc.queryForList(
            "SELECT id FROM doctor_profiles WHERE user_id = ?", String.class, userId);
        List<String> plans = profiles.isEmpty() ? List.of() : jdbc.queryForList(
            "SELECT id FROM medication_plans WHERE created_by = ? OR profile_id IN (" + marks(profiles.size()) + ")",
            String.class, concat(userId, profiles));
        List<String> prescriptions = profiles.isEmpty() ? List.of() : jdbc.queryForList(
            "SELECT id FROM prescriptions WHERE created_by = ? OR profile_id IN (" + marks(profiles.size()) + ")"
                + (doctors.isEmpty() ? "" : " OR doctor_id IN (" + marks(doctors.size()) + ")"),
            String.class, concat(userId, profiles, doctors));

        jdbc.update("DELETE FROM reminder_deliveries WHERE user_id=?", userId);
        jdbc.update("DELETE FROM user_reminder_channels WHERE user_id=?", userId);
        jdbc.update("DELETE FROM phone_verification_events WHERE user_id=?", userId);
        if (!plans.isEmpty()) {
            jdbc.update("DELETE FROM reminder_deliveries WHERE task_id IN (SELECT id FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + "))", plans.toArray());
            jdbc.update("DELETE FROM plan_origins WHERE plan_id IN (" + marks(plans.size()) + ")", plans.toArray());
        }
        // A doctor's already handed-off source is retained by the blocker below.
        jdbc.update("DELETE FROM doctor_plan_invitations WHERE doctor_user_id=? AND accepted_by IS NULL", userId);
        if (!profiles.isEmpty()) jdbc.update("UPDATE plan_imports SET profile_id=NULL WHERE profile_id IN (" + marks(profiles.size()) + ")", profiles.toArray());
        jdbc.update("DELETE FROM plan_imports WHERE owner_id=?", userId);

        /*
         * 问答数据按"引用 → 消息 → 图片"的顺序清，且必须先于任何 ai_conversations 删除：
         * ai_messages 的外键没有级联，档案级与人级两处删对话都依赖这里先清干净，
         * 否则只要这个账号用过问答，注销就会在数据库外键上失败。
         * 聊天图片（含用药资料照片）属于"注销即删除"的个人数据，一并清掉。
         */
        jdbc.update("DELETE FROM ai_citations WHERE ai_message_id IN ("
            + "SELECT id FROM ai_messages WHERE conversation_id IN ("
            + "SELECT id FROM ai_conversations WHERE requester_id = ?))", userId);
        jdbc.update("DELETE FROM ai_messages WHERE conversation_id IN ("
            + "SELECT id FROM ai_conversations WHERE requester_id = ?)", userId);
        jdbc.update("DELETE FROM ai_images WHERE owner_id = ?", userId);

        // ---- 档案下的用药数据：记录 → 任务 → 计划 → 处方 ----
        jdbc.update("DELETE FROM medication_records WHERE actor_id = ?", userId);
        if (!plans.isEmpty()) {
            jdbc.update("DELETE FROM medication_records WHERE reminder_task_id IN ("
                + "SELECT id FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + "))", plans.toArray());
            // 延后生成的新任务用 source_task_id 指回原任务，形成自引用外键。
            // 同一批任务互相引用时，直接删会被"父行被子行引用"拦住；这些行本来都要删，
            // 先把谱系指针清空再删，不会丢失任何要保留的信息。
            jdbc.update("UPDATE reminder_tasks SET source_task_id = NULL WHERE plan_id IN ("
                + marks(plans.size()) + ")", plans.toArray());
            jdbc.update("DELETE FROM reminder_tasks WHERE plan_id IN (" + marks(plans.size()) + ")", plans.toArray());
        }
        if (!prescriptions.isEmpty()) {
            // prescriptions.current_version_id 指向 prescription_versions，环形引用，先把指针断开才能删版本
            jdbc.update("UPDATE prescriptions SET current_version_id = NULL WHERE id IN ("
                + marks(prescriptions.size()) + ")", prescriptions.toArray());
        }
        if (!plans.isEmpty()) {
            jdbc.update("DELETE FROM medication_plans WHERE id IN (" + marks(plans.size()) + ")", plans.toArray());
        }
        jdbc.update("DELETE FROM medicines WHERE created_by=? AND status='DRAFT' AND NOT EXISTS (SELECT 1 FROM medication_plans p WHERE p.medicine_id=medicines.id)", userId);
        if (!prescriptions.isEmpty()) {
            jdbc.update("DELETE FROM prescription_reviews WHERE prescription_version_id IN ("
                + "SELECT id FROM prescription_versions WHERE prescription_id IN (" + marks(prescriptions.size()) + "))",
                prescriptions.toArray());
            jdbc.update("DELETE FROM special_medicine_requests WHERE prescription_id IN ("
                + marks(prescriptions.size()) + ")", prescriptions.toArray());
            jdbc.update("DELETE FROM prescription_versions WHERE prescription_id IN ("
                + marks(prescriptions.size()) + ")", prescriptions.toArray());
            jdbc.update("DELETE FROM prescriptions WHERE id IN (" + marks(prescriptions.size()) + ")", prescriptions.toArray());
        }
        if (!doctors.isEmpty()) {
            jdbc.update("DELETE FROM prescription_reviews WHERE reviewer_doctor_id IN ("
                + marks(doctors.size()) + ")", doctors.toArray());
        }

        // ---- 档案本身及其外围记录 ----
        if (!profiles.isEmpty()) {
            jdbc.update("DELETE FROM special_medicine_requests WHERE applicant_id = ? OR profile_id IN ("
                + marks(profiles.size()) + ")", concat(userId, profiles));
            jdbc.update("DELETE FROM alarm_actions WHERE alarm_id IN (SELECT id FROM security_alarms WHERE target_profile_id IN ("
                + marks(profiles.size()) + "))", profiles.toArray());
            jdbc.update("DELETE FROM security_alarms WHERE target_profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
            jdbc.update("DELETE FROM ai_conversations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());

            jdbc.update("DELETE FROM care_authorizations WHERE family_relation_id IN ("
                + "SELECT id FROM family_relations WHERE profile_id IN (" + marks(profiles.size()) + "))",
                profiles.toArray());
            jdbc.update("DELETE FROM family_invitations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
            jdbc.update("DELETE FROM family_relations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
            jdbc.update("DELETE FROM patient_doctor_relations WHERE profile_id IN (" + marks(profiles.size()) + ")",
                profiles.toArray());
        }

        // ---- 以"人"为主体的记录 ----
        jdbc.update("DELETE FROM special_medicine_requests WHERE applicant_id = ?", userId);
        jdbc.update("UPDATE special_medicine_requests SET reviewer_id = NULL WHERE reviewer_id = ?", userId);
        jdbc.update("DELETE FROM security_alarms WHERE trigger_user_id = ?", userId);
        // 问答的引用/消息/图片已在前面统一清理，这里只剩对话本身
        jdbc.update("DELETE FROM ai_conversations WHERE requester_id = ?", userId);

        jdbc.update("DELETE FROM care_authorizations WHERE granted_by = ?", userId);
        jdbc.update("DELETE FROM family_invitations WHERE inviter_id = ? OR invitee_id = ?", userId, userId);
        jdbc.update("UPDATE family_invitations SET invitee_id = NULL WHERE invitee_id = ?", userId);
        jdbc.update("DELETE FROM family_relations WHERE related_user_id = ? OR confirmed_by = ?", userId, userId);
        jdbc.update("DELETE FROM patient_doctor_relations WHERE applicant_id = ? OR confirmer_id = ?", userId, userId);

        if (!doctors.isEmpty()) {
            jdbc.update("DELETE FROM doctor_credential_reviews WHERE doctor_id IN (" + marks(doctors.size()) + ")",
                doctors.toArray());
            jdbc.update("DELETE FROM doctor_institution_bindings WHERE doctor_id IN (" + marks(doctors.size()) + ")",
                doctors.toArray());
        }
        jdbc.update("UPDATE doctor_institution_bindings SET reviewed_by = NULL WHERE reviewed_by = ?", userId);

        // 别人可能把"当前档案"指向这个账号的档案（例如家属共用），先解除引用再删档案
        if (!profiles.isEmpty()) {
            jdbc.update("UPDATE users SET current_profile_id = NULL WHERE current_profile_id IN ("
                + marks(profiles.size()) + ")", profiles.toArray());
            jdbc.update("DELETE FROM medication_profiles WHERE id IN (" + marks(profiles.size()) + ")", profiles.toArray());
        }
        jdbc.update("DELETE FROM doctor_profiles WHERE user_id = ?", userId);

        // ---- 账号自身的凭据与轨迹 ----
        jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM login_logs WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", userId);
        jdbc.update("UPDATE user_roles SET granted_by = NULL WHERE granted_by = ?", userId);
        jdbc.update("DELETE FROM password_reset_requests WHERE user_id = ?", userId);
        // 站内消息只有收件人自己会看，随账号一起物理删除；否则注销后仍留着"你的资质已通过"这类行
        jdbc.update("DELETE FROM user_notifications WHERE user_id = ?", userId);
        jdbc.update("UPDATE password_reset_requests SET handled_by = NULL WHERE handled_by = ?", userId);
        // 审计只把"操作人"置空，记录本身保留：否则删一个账号会把别人的操作历史一起抹掉
        jdbc.update("UPDATE audit_logs SET actor_id = NULL WHERE actor_id = ?", userId);

        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    /**
     * 找出"这个账号以操作人身份留下的公共数据"。
     *
     * 这些行（药品目录、机构、说明书审核、告警处置）不只是他自己的东西，
     * 删掉会让别人看到的数据凭空消失；而它们的操作人列又是 NOT NULL，
     * 没法置空。所以这种情况拒绝删除，把选择权交回管理员。
     */
    public boolean hasSharedRecords(String userId) { return !findAuthoredSharedRecords(userId).isEmpty(); }
    private List<String> findAuthoredSharedRecords(String userId) {
        List<String> blockers = new ArrayList<>();
        check(blockers, "已交接的计划来源", "SELECT COUNT(*) FROM doctor_plan_invitations WHERE doctor_user_id=? AND accepted_by IS NOT NULL", userId);
        check(blockers, "医疗机构", "SELECT COUNT(*) FROM medical_institutions WHERE created_by = ?", userId);
        check(blockers, "药品目录", "SELECT COUNT(*) FROM medicines WHERE created_by = ? AND COALESCE(status,'PUBLISHED')<>'DRAFT'", userId);
        check(blockers, "他人档案的用药来源", "SELECT COUNT(*) FROM plan_origins o JOIN medication_plans p ON p.id=o.plan_id WHERE o.provided_by=? AND p.profile_id NOT IN (SELECT id FROM medication_profiles WHERE owner_user_id=? OR primary_contact_user_id=? OR created_by=?)", userId,userId,userId,userId);
        check(blockers, "药品分类", "SELECT COUNT(*) FROM medicine_categories WHERE created_by = ?", userId);
        check(blockers, "分类版本", "SELECT COUNT(*) FROM medicine_category_versions WHERE created_by = ?", userId);
        check(blockers, "说明书审核", "SELECT COUNT(*) FROM medicine_leaflets WHERE reviewed_by = ?", userId);
        check(blockers, "特殊药品目录", "SELECT COUNT(*) FROM special_medicine_catalog WHERE maintained_by = ?", userId);
        check(blockers, "告警处置记录", "SELECT COUNT(*) FROM alarm_actions WHERE operator_id = ?", userId);
        check(blockers, "资质审核记录", "SELECT COUNT(*) FROM doctor_credential_reviews WHERE reviewer_id = ?", userId);
        check(blockers, "他人处方的版本",
            "SELECT COUNT(*) FROM prescription_versions v WHERE v.created_by = ? "
                + "AND v.prescription_id NOT IN (SELECT id FROM prescriptions WHERE created_by = ? "
                + "OR profile_id IN (SELECT id FROM medication_profiles WHERE owner_user_id = ? OR created_by = ? "
                + "OR primary_contact_user_id = ?))",
            userId, userId, userId, userId, userId);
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

    private static Object[] concat(Object first, List<String> second, List<String> third) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.addAll(second);
        all.addAll(third);
        return all.toArray();
    }
}
