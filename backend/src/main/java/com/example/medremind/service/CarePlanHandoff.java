package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.FamilyDtos.TransferPlan;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.FamilyRepository.CareRequestRow;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/** 沿用照护申请的审批事务。只交接本人确认的未来提醒，不搬运历史记录或原始处方资料。 */
@Service
class CarePlanHandoff {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CryptoService crypto;
    private final AuditService audit;

    private final ReminderService reminders;

    CarePlanHandoff(JdbcTemplate jdbc, ObjectMapper json, CryptoService crypto, AuditService audit, ReminderService reminders) {
        this.reminders = reminders;
        this.jdbc = jdbc;
        this.json = json;
        this.crypto = crypto;
        this.audit = audit;
    }

    void requireActiveSender(String id) {
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND status='ACTIVE' AND closed_at IS NULL FOR UPDATE", id).isEmpty())
            throw new BusinessException("CARE_ACCOUNT_INVALID", "发送账号不可用，请重新核对", HttpStatus.CONFLICT);
    }

    private record Source(String id, TransferPlan preview) {}

    // 复核双方和原档案的关系，不能用另一个家人的授权补发。
    private boolean authorized(CareRequestRow row, boolean lock) {
        return !jdbc.queryForList("""
            SELECT r.id FROM family_relations r
            JOIN care_authorizations a ON a.family_relation_id=r.id
            JOIN medication_profiles p ON p.id=r.profile_id
            WHERE r.id=? AND r.profile_id=? AND r.related_user_id=? AND r.status='ACTIVE'
              AND p.owner_user_id=? AND p.status='ACTIVE' AND p.id=?
              AND a.permission_code='ADD_OTC_REMINDER' AND a.revoked_at IS NULL
              AND (a.expires_at IS NULL OR a.expires_at>CURRENT_TIMESTAMP)
            """ + (lock ? " FOR UPDATE" : ""), row.relationId(), row.profileId(), row.requesterId(),
            row.targetUserId(), row.offeredProfileId()).isEmpty();
    }

    void requireAuthorized(CareRequestRow row) {
        if (!authorized(row, true)) throw new BusinessException("PLAN_SHARE_FORBIDDEN",
            "当前档案未授权代建计划或授权已失效", HttpStatus.FORBIDDEN);
    }

    private List<Source> available(String owner, String profile, boolean receiving) {
        // 不允许转交本人档案、他人授权查看的计划或需要单独审核的处方、特药计划。
        return jdbc.query("""
            SELECT p.id,m.display_name,p.medicine_id,p.dosage_text,p.dose_amount,p.dose_unit,p.frequency_text,
                   p.schedule_rule,p.start_date,p.end_date,
                   (SELECT MIN(t.scheduled_at) FROM reminder_tasks t WHERE t.plan_id=p.id
                     AND t.status='PENDING' AND t.scheduled_at>?) AS next_at
              FROM medication_plans p JOIN medicines m ON m.id=p.medicine_id
              JOIN medication_profiles f ON f.id=p.profile_id
              JOIN users u ON u.id=f.primary_contact_user_id AND u.status='ACTIVE' AND u.closed_at IS NULL
             WHERE f.id=? AND f.status='ACTIVE'
               AND ((f.owner_user_id IS NULL AND f.primary_contact_user_id=?)
                    OR (f.owner_user_id IS NOT NULL AND p.care_pending=1 AND (?=1 OR EXISTS (
                      SELECT 1 FROM care_requests c WHERE c.offered_profile_id=f.id AND c.requester_id=?
                        AND c.status='APPROVED' AND c.profile_id=f.id AND c.plans_only=0))))
               AND f.profile_type='DEPENDENT'
               AND p.status='ACTIVE' AND p.deleted_at IS NULL AND p.paused_at IS NULL
               AND (p.end_date IS NULL OR p.end_date>=CURRENT_DATE)
               AND p.source_type IN ('GUARDIAN_OTC','SELF_OTC')
             ORDER BY p.id
            """ + (receiving ? " FOR UPDATE" : ""), (rs, i) -> {
            String id = rs.getString("id");
            String rule = rs.getString("schedule_rule");
            if (rule == null || rule.isBlank()) return null;
            String name = rs.getString("display_name");
            String dosage = crypto.decrypt(rs.getString("dosage_text"));
            String freq = rs.getString("frequency_text");
            String start = rs.getString("start_date"), end = rs.getString("end_date");
            try {
                List<String> times = new ArrayList<>();
                json.readTree(rule).path("times").forEach(time -> times.add(time.asText()));
                if (times.isEmpty() || (dosage != null && dosage.isBlank() && !rs.getString("dosage_text").isBlank())) return null;
                // 申请中只保存内容指纹，改药、改量或改排期后必须重新选择并发送。
                String token = crypto.lookupHash(json.writeValueAsString(Arrays.asList(profile, id, name,
                    rs.getString("medicine_id"), dosage, rs.getString("dose_amount"), rs.getString("dose_unit"),
                    freq, rule, start, end)));
                return new Source(id, new TransferPlan(token, name, dosage, freq, times, start, end,
                    rs.getTimestamp("next_at") == null ? null : rs.getTimestamp("next_at").toLocalDateTime().toString()));
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalidRule) {
                return null;
            }
        }, LocalDateTime.now(), profile, owner, receiving ? 1 : 0, owner).stream().filter(Objects::nonNull).toList();
    }

    List<TransferPlan> choices(User user, String profile) {
        return available(user.getId(), profile, false).stream().map(Source::preview).toList();
    }

    private static BusinessException changed() {
        return new BusinessException("PLAN_BUNDLE_CHANGED", "计划已变更或没有待提醒的时间点，请重新选择并发送", HttpStatus.CONFLICT);
    }

    private List<Source> matching(String sender, String profile, List<String> tokens, boolean lock) {
        return available(sender, profile, lock).stream().filter(p -> tokens.contains(p.preview().token())).toList();
    }

    String select(User user, String profile, List<String> tokens) {
        if (tokens == null || tokens.isEmpty() || tokens.size() > 100 || tokens.stream().anyMatch(Objects::isNull)
            || matching(user.getId(), profile, tokens, false).size() != tokens.size()) throw changed();
        return String.join(",", tokens);
    }

    List<TransferPlan> preview(CareRequestRow row) {
        if (row.planBundle() == null || !"PENDING".equals(row.status())
            || LocalDateTime.now().isAfter(LocalDateTime.parse(row.expiresAt()))
            || (row.plansOnly() && !authorized(row, false))) return List.of();
        List<String> tokens = Arrays.asList(row.planBundle().split(","));
        var plans = matching(row.requesterId(), row.offeredProfileId(), tokens, false);
        return plans.size() == tokens.size() ? plans.stream().map(Source::preview).toList() : List.of();
    }

    // 归属变更与审批在同一事务中。未选中的计划留待补发，服药事实不变。
    void prepare(String profile) {
        // 专项审核、暂停或无法通过此流程补发的在用计划不可被静默停用。
        if (!jdbc.queryForList("""
            SELECT id FROM medication_plans WHERE profile_id=? AND status='ACTIVE' AND deleted_at IS NULL
              AND (end_date IS NULL OR end_date>=CURRENT_DATE)
              AND (source_type IS NULL OR source_type NOT IN ('GUARDIAN_OTC','SELF_OTC') OR paused_at IS NOT NULL)
            FOR UPDATE
            """, profile).isEmpty()) {
            throw new BusinessException("CARE_PLAN_REVIEW", "存在暂停或需专项审核的计划，请先核对原档案再重试", HttpStatus.CONFLICT);
        }
        jdbc.update("""
            UPDATE medication_plans SET care_pending=1, reminder_enabled=0
             WHERE profile_id=? AND status='ACTIVE' AND deleted_at IS NULL AND (end_date IS NULL OR end_date>=CURRENT_DATE)
            """, profile);
        jdbc.update("""
            UPDATE reminder_tasks SET status='CANCELLED', postponed_until=NULL
             WHERE status IN ('PENDING','POSTPONED') AND plan_id IN
             (SELECT id FROM medication_plans WHERE profile_id=? AND care_pending=1)
            """, profile);
    }

    void apply(User recipient, CareRequestRow row, String target, List<String> confirmed) {
        if (row.planBundle() == null) {
            if (confirmed != null && !confirmed.isEmpty()) throw changed();
            return;
        }
        var expected = Arrays.asList(row.planBundle().split(","));
        if (confirmed == null || expected.size() != confirmed.size() || !confirmed.containsAll(expected))
            throw new BusinessException("PLAN_CONFIRM_REQUIRED", "请先核对所附计划和提醒安排", HttpStatus.CONFLICT);
        if (row.plansOnly()) requireAuthorized(row);
        var plans = matching(row.requesterId(), row.offeredProfileId(), expected, true);
        if (plans.size() != expected.size()) throw changed();
        for (Source source : plans) {
            if (!jdbc.queryForList("""
                SELECT d.id FROM medication_plans d JOIN medication_plans s ON s.id=?
                WHERE d.care_pending=0 AND d.profile_id=? AND d.status='ACTIVE' AND d.deleted_at IS NULL
                  AND d.medicine_id=s.medicine_id
                  AND (d.end_date IS NULL OR d.end_date>=s.start_date)
                  AND (s.end_date IS NULL OR s.end_date>=d.start_date) FOR UPDATE
                """, source.id(), target).isEmpty()) {
                throw new BusinessException("PLAN_CONFLICT", source.preview().medicineName()
                    + "已存在时间重叠的计划，请核对后再接收", HttpStatus.CONFLICT);
            }

            if (jdbc.update("""
                UPDATE medication_plans SET care_pending=0,shared_by=?
                 WHERE id=? AND profile_id=? AND care_pending=1 AND status='ACTIVE' AND deleted_at IS NULL
                """, row.requesterId(), source.id(), target) != 1) throw changed();
            if (row.startReminder()) {
                reminders.enablePlanForCareHandoff(recipient, source.id());
            }
            audit.record(recipient, "CARE_PLAN_RECEIVE", "用药计划", source.id(), "SUCCESS",
                Map.of("requestId", row.id(), "startReminder", row.startReminder()));
        }
    }
}
