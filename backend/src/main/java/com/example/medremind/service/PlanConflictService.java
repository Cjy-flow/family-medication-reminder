package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.PlanConflictDtos;
import com.example.medremind.dto.PlanImportDtos.Candidate;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.InteractionRepository;
import com.example.medremind.repository.InteractionRepository.InteractionRow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 用药计划冲突检查。
 *
 * 不是只看日期区间：同一药品 10 日中午结束、另一条 10 日中午开始，
 * 日期虽然落在同一天，实际首尾相接；这里用具体服药时刻算真实区间：
 * - 同一有效成分且实际时段重叠：阻断保存（同一时段重复服药风险）；
 * - 同一药品前后两个计划间隔不足 24 小时：发出警告；
 * - 不同药品存在知识库相互作用，且处于同一时段或换药衔接 24 小时内：发出警告。
 */
@Service
public class PlanConflictService {

    private static final int TRANSITION_HOURS = 24;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final InteractionRepository interactionRepository;
    private final MedicationProfileService profiles;
    private final ObjectMapper json;

    public PlanConflictService(JdbcTemplate jdbc, InteractionRepository interactionRepository,
                               MedicationProfileService profiles, ObjectMapper json) {
        this.jdbc = jdbc;
        this.interactionRepository = interactionRepository;
        this.profiles = profiles;
        this.json = json;
    }

    private record MedicineInfo(String id, String displayName, String genericName) { }

    private record Slot(String key, String planId, MedicineInfo medicine,
                        LocalDate startDate, int durationDays, int intervalDays,
                        List<String> times, boolean incoming) {
        LocalDateTime startAt() {
            return startDate.atTime(LocalTime.parse(times.get(0)));
        }
        LocalDateTime endAt() {
            int lastOffset = durationDays <= 1 ? 0 : ((durationDays - 1) / Math.max(1, intervalDays)) * Math.max(1, intervalDays);
            return startDate.plusDays(lastOffset).atTime(LocalTime.parse(times.get(times.size() - 1)));
        }
    }

    @Transactional(readOnly = true)
    public PlanConflictDtos.CheckResponse check(User user, PlanConflictDtos.CheckRequest req) {
        // 补充新计划的照护人可能只有 ADD_OTC_REMINDER（能向该档案发送计划），不强制要求额外查看权限；
        // 查看已有计划做冲突比对属于发送前的必要校验。
        boolean canView = profiles.hasPermissionForUser(user.getId(), req.profileId(), "VIEW_REMINDERS");
        if (!canView && !profiles.hasPermissionForUser(user.getId(), req.profileId(), "ADD_OTC_REMINDER")) {
            throw new BusinessException("PROFILE_NOT_FOUND", "档案不存在或无权访问", HttpStatus.NOT_FOUND);
        }
        String exclude = blank(req.excludePlanId());
        List<Slot> existing = existingSlots(req.profileId(), exclude, false);
        List<Slot> incoming = new ArrayList<>();
        for (int i = 0; i < req.plans().size(); i++) {
            incoming.add(candidateSlot(req.plans().get(i), "new-" + i, true));
        }

        List<PlanConflictDtos.Warning> conflicts = new ArrayList<>();
        List<PlanConflictDtos.Warning> warnings = new ArrayList<>();
        Map<String, PlanConflictDtos.Warning> seen = new LinkedHashMap<>();

        Map<String, List<InteractionRow>> rowsByMedicine = interactionRows(existing, incoming);
        for (int i = 0; i < incoming.size(); i++) {
            Slot incomingSlot = incoming.get(i);
            for (Slot other : existing) {
                compare(incomingSlot, other, rowsByMedicine, conflicts, warnings, seen);
            }
            for (int j = i + 1; j < incoming.size(); j++) {
                compare(incomingSlot, incoming.get(j), rowsByMedicine, conflicts, warnings, seen);
            }
        }
        if (!canView) {
            // 只有发送权限时保留阻断与提示，不返回原计划药名、日期、相互作用明细。
            if (!conflicts.isEmpty()) conflicts = List.of(new PlanConflictDtos.Warning("PLAN_CONFLICT",
                "BLOCK", "计划冲突", "存在重叠安排，请联系档案本人核对。", null,null,null,null));
            if (!warnings.isEmpty()) warnings = List.of(new PlanConflictDtos.Warning("CHECK_REQUIRED",
                "WARN", "需要核对", "请与档案本人核对原有用药安排。", null,null,null,null));
        }
        return new PlanConflictDtos.CheckResponse(conflicts, warnings, InteractionService.DISCLAIMER);
    }

    /**
     * 服务端保存/确认新版本时的硬冲突校验：同一有效成分实际服药时段重叠即拒绝。
     * 首尾恰好相接（如 10 日 12:00 结束、同日 12:00 开始）不算重叠，由预检发出间隔警告。
     */
    public void requireNoOverlap(String profileId, String medicineId, String medicineName,
                                 LocalDate startDate, Integer durationDays, Integer intervalDays,
                                 List<String> times, String excludePlanId) {
        // 同档案的正式写入串行复核，避免两个计划同时通过预检。
        jdbc.queryForList("SELECT id FROM medication_profiles WHERE id=? FOR UPDATE", profileId);
        MedicineInfo medicine = lookup(medicineId, medicineName);
        Slot incoming = new Slot("incoming", null, medicine, startDate,
            durationDays == null ? 1 : Math.max(1, durationDays),
            intervalDays == null ? 1 : Math.max(1, intervalDays),
            normalizeTimes(times), true);
        for (Slot existing : existingSlots(profileId, blank(excludePlanId), true)) {
            if (!sameDrug(incoming.medicine, existing.medicine)) continue;
            if (overlaps(incoming, existing)) {
                throw new BusinessException("PLAN_CONFLICT",
                    "同一药品在同一时段只能有一条计划，请核对已有安排。",
                    HttpStatus.CONFLICT);
            }
        }
    }

    private void compare(Slot a, Slot b, Map<String, List<InteractionRow>> rowsByMedicine,
                         List<PlanConflictDtos.Warning> conflicts,
                         List<PlanConflictDtos.Warning> warnings,
                         Map<String, PlanConflictDtos.Warning> seen) {
        if (a.planId() != null && a.planId().equals(b.planId())) return;
        Slot first = a.startAt().isAfter(b.startAt()) ? b : a;
        Slot second = first == a ? b : a;
        LocalDateTime firstStart = first.startAt();
        LocalDateTime firstEnd = first.endAt();
        LocalDateTime secondStart = second.startAt();
        LocalDateTime secondEnd = second.endAt();
        boolean overlap = overlaps(first, second);
        long gapMinutes = overlap ? -1 : Math.max(0,
            Duration.between(firstEnd, secondStart).toMinutes());
        // 非重叠时按开始顺序排，但若 a/b 的区间嵌套在外层，first/second 仍取到实际先后；
        // 保证非重叠时 firstEnd <= secondStart。
        if (!overlap && firstEnd.isAfter(secondStart)) {
            // 只有一条区间被另一条完全包含才会进入这里，那属于重叠，前面已处理。
            overlap = true;
        }
        boolean nearby = overlap || gapMinutes < TRANSITION_HOURS * 60L;

        if (sameDrug(a.medicine, b.medicine)) {
            if (overlap) {
                String key = "SAME_OVERLAP|" + pairKey(a, b);
                if (seen.containsKey(key)) return;
                String msg = "「" + a.medicine.displayName() + "」的用药周期与另一条「" + b.medicine.displayName()
                    + "」计划重叠（" + DATE_TIME.format(firstStart) + " 至 " + DATE_TIME.format(firstEnd) + " 与 "
                    + DATE_TIME.format(secondStart) + " 至 " + DATE_TIME.format(secondEnd)
                    + "）。同一用药周期内药名不能重复，请调整周期或先停止原计划。";
                PlanConflictDtos.Warning w = new PlanConflictDtos.Warning("SAME_MEDICINE_OVERLAP", "HIGH",
                    "同一周期药名重复", msg, a.medicine.displayName(), b.medicine.displayName(),
                    DATE_TIME.format(firstStart), DATE_TIME.format(firstEnd));
                seen.put(key, w);
                conflicts.add(w);
                return;
            }
            if (gapMinutes < TRANSITION_HOURS * 60L) {
                String key = "SAME_INTERVAL|" + pairKey(a, b);
                if (seen.containsKey(key)) return;
                String gapText = gapMinutes == 0 ? "首尾时刻相接（间隔 0 分钟）"
                    : "仅间隔 " + durationText(gapMinutes);
                String msg = "「" + first.medicine.displayName() + "」上一计划于 " + DATE_TIME.format(firstEnd)
                    + " 结束，下一计划于 " + DATE_TIME.format(secondStart) + " 开始，" + gapText
                    + "，不足 24 小时安全间隔。请核对是否重复服用或调整开始时间。";
                PlanConflictDtos.Warning w = new PlanConflictDtos.Warning("SAME_MEDICINE_INTERVAL", "WARN",
                    "同药计划间隔过短", msg, first.medicine.displayName(), second.medicine.displayName(),
                    DATE_TIME.format(firstEnd), DATE_TIME.format(secondStart));
                seen.put(key, w);
                warnings.add(w);
            }
            return;
        }

        if (!nearby) return;
        List<InteractionRow> hits = interactionsBetween(a.medicine, b.medicine, rowsByMedicine);
        if (hits.isEmpty()) return;
        InteractionRow hit = hits.get(0);
        String key = (overlap ? "INTERACTION_SAME|" : "INTERACTION_TRANSITION|") + pairKey(a, b) + "|" + hit.id();
        if (seen.containsKey(key)) return;
        String risk = InteractionService.riskLabel(hit.riskLevel());
        String source = "（来源：" + nullToEmpty(hit.sourceTitle()) + " " + nullToEmpty(hit.sourceVersion()) + "）";
        String details = "风险等级：" + risk + "。" + nullToEmpty(hit.summary()) + " 建议：" + nullToEmpty(hit.advice()) + source;
        PlanConflictDtos.Warning w;
        if (overlap) {
            String msg = "「" + a.medicine.displayName() + "」与「" + b.medicine.displayName()
                + "」在同一用药周期内存在相互作用。" + details;
            w = new PlanConflictDtos.Warning("INTERACTION_SAME_CYCLE", "WARN", "同一用药周期药效冲突", msg,
                a.medicine.displayName(), b.medicine.displayName(),
                DATE_TIME.format(firstStart), DATE_TIME.format(secondEnd));
        } else {
            String msg = "「" + first.medicine.displayName() + "」于 " + DATE_TIME.format(firstEnd)
                + " 结束，「" + second.medicine.displayName() + "」于 " + DATE_TIME.format(secondStart)
                + " 开始，换药衔接间隔不足 24 小时，两药存在相互作用。" + details;
            w = new PlanConflictDtos.Warning("INTERACTION_TRANSITION", "WARN", "换药衔接副作用警示", msg,
                a.medicine.displayName(), b.medicine.displayName(),
                DATE_TIME.format(firstEnd), DATE_TIME.format(secondStart));
        }
        seen.put(key, w);
        warnings.add(w);
    }

    private String durationText(long minutes) {
        if (minutes < 60) return minutes + " 分钟";
        long hours = minutes / 60;
        long rest = minutes % 60;
        return rest == 0 ? hours + " 小时" : hours + " 小时 " + rest + " 分钟";
    }

    private List<InteractionRow> interactionsBetween(MedicineInfo a, MedicineInfo b,
                                                     Map<String, List<InteractionRow>> rowsByMedicine) {
        List<InteractionRow> hits = new ArrayList<>();
        if (a.id() != null) collect(rowsByMedicine.getOrDefault(a.id(), List.of()), a, b, hits);
        if (b.id() != null) collect(rowsByMedicine.getOrDefault(b.id(), List.of()), b, a, hits);
        return hits;
    }

    private void collect(List<InteractionRow> rows, MedicineInfo source, MedicineInfo other, List<InteractionRow> hits) {
        for (InteractionRow row : rows) {
            if (!matches(row.interactingGeneric(), other.genericName())) continue;
            boolean duplicate = hits.stream().anyMatch(hit -> hit.id().equals(row.id()));
            if (!duplicate) hits.add(row);
        }
    }

    private Map<String, List<InteractionRow>> interactionRows(List<Slot> existing, List<Slot> incoming) {
        Set<String> ids = new LinkedHashSet<>();
        for (Slot slot : existing) if (slot.medicine().id() != null) ids.add(slot.medicine().id());
        for (Slot slot : incoming) if (slot.medicine().id() != null) ids.add(slot.medicine().id());
        if (ids.isEmpty()) return Map.of();
        Map<String, List<InteractionRow>> grouped = new HashMap<>();
        for (InteractionRow row : interactionRepository.activeForMedicines(new ArrayList<>(ids))) {
            grouped.computeIfAbsent(row.medicineId(), key -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    private List<Slot> existingSlots(String profileId, String excludePlanId, boolean locking) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT p.id, p.medicine_id, m.display_name, m.generic_name,
                   p.start_date, p.end_date, p.schedule_rule
              FROM medication_plans p
              JOIN medicines m ON m.id = p.medicine_id
             WHERE p.profile_id = ? AND p.status = 'ACTIVE' AND p.deleted_at IS NULL
               AND p.care_pending = 0 AND p.paused_at IS NULL AND p.reminder_enabled = TRUE
               AND (p.end_date IS NULL OR p.end_date >= CURRENT_DATE)
             ORDER BY p.start_date, p.id
            """ + (locking ? " FOR UPDATE" : ""), profileId);
        List<Slot> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String id = String.valueOf(row.get("id"));
            if (id.equals(excludePlanId)) continue;
            MedicineInfo medicine = new MedicineInfo(String.valueOf(row.get("medicine_id")),
                String.valueOf(row.get("display_name")),
                row.get("generic_name") == null ? String.valueOf(row.get("display_name"))
                    : String.valueOf(row.get("generic_name")));
            LocalDate start = toDate(row.get("start_date"));
            LocalDate end = toDate(row.get("end_date"));
            JsonNode rule = parseRule(row.get("schedule_rule"));
            List<String> times = normalizeTimes(rule == null ? null : stringList(rule.path("times")));
            int intervalDays = rule == null ? 1 : Math.max(1, rule.path("intervalDays").asInt(1));
            int durationDays = rule == null ? 0 : rule.path("durationDays").asInt(0);
            if (durationDays <= 0) {
                durationDays = end == null ? 7 : (int) Math.max(1, ChronoUnit.DAYS.between(start, end) + 1);
            }
            result.add(new Slot(id, id, medicine, start, durationDays, intervalDays, times, false));
        }
        return result;
    }

    private Slot candidateSlot(Candidate plan, String key, boolean incoming) {
        LocalDate start;
        try {
            start = LocalDate.parse(plan.startDate());
        } catch (Exception e) {
            throw new BusinessException("INVALID_PLAN_DATE", "请填写有效的开始日期", HttpStatus.BAD_REQUEST);
        }
        MedicineInfo medicine = lookup(blank(plan.medicineId()), plan.medicineName());
        return new Slot(key, null, medicine, start,
            plan.durationDays() == null ? 1 : Math.max(1, plan.durationDays()),
            plan.intervalDays() == null ? 1 : Math.max(1, plan.intervalDays()),
            normalizeTimes(plan.times()), incoming);
    }

    private MedicineInfo lookup(String medicineId, String medicineName) {
        String id = blank(medicineId);
        if (id != null) {
            List<MedicineInfo> rows = jdbc.query(
                "SELECT id, display_name, generic_name FROM medicines WHERE id = ?",
                (rs, i) -> new MedicineInfo(rs.getString("id"), rs.getString("display_name"),
                    rs.getString("generic_name") == null ? rs.getString("display_name") : rs.getString("generic_name")),
                id);
            if (!rows.isEmpty()) return rows.get(0);
        }
        String name = blank(medicineName);
        if (name != null) {
            List<MedicineInfo> rows = jdbc.query("""
                SELECT id, display_name, generic_name FROM medicines
                 WHERE display_name = ? OR generic_name = ?
                 ORDER BY CASE WHEN status = 'PUBLISHED' THEN 0 ELSE 1 END, id
                 LIMIT 1
                """, (rs, i) -> new MedicineInfo(rs.getString("id"), rs.getString("display_name"),
                    rs.getString("generic_name") == null ? rs.getString("display_name") : rs.getString("generic_name")),
                name, name);
            if (!rows.isEmpty()) return rows.get(0);
        }
        return new MedicineInfo(null, name == null ? "未命名药品" : name,
            name == null ? "未命名药品" : name);
    }

    private JsonNode parseRule(Object raw) {
        if (raw == null) return null;
        String text = raw instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(raw);
        if (text.isBlank()) return null;
        try {
            return json.readTree(text);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> stringList(JsonNode array) {
        if (array == null || !array.isArray()) return List.of();
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static List<String> normalizeTimes(List<String> times) {
        List<String> result = new ArrayList<>();
        if (times != null) {
            for (String time : times) {
                if (time == null) continue;
                try {
                    result.add(LocalTime.parse(time.trim()).toString());
                } catch (Exception ignored) { }
            }
        }
        result.sort(Comparator.naturalOrder());
        if (result.isEmpty()) result.add("08:00");
        return result;
    }

    private static boolean overlaps(Slot a, Slot b) {
        // 两条单次计划发生在同一时刻，或同起始时刻，不能按首尾接续处理。
        return a.startAt().equals(b.startAt())
            || (a.startAt().isBefore(b.endAt()) && b.startAt().isBefore(a.endAt()));
    }

    private static boolean sameDrug(MedicineInfo a, MedicineInfo b) {
        if (a.id() != null && b.id() != null && a.id().equals(b.id())) return true;
        if (sameName(a.genericName(), b.genericName())) return true;
        if (sameName(a.genericName(), b.displayName()) || sameName(a.displayName(), b.genericName())) return true;
        return sameName(a.displayName(), b.displayName());
    }

    private static boolean sameName(String a, String b) {
        String left = normalize(a);
        return !left.isEmpty() && left.equals(normalize(b));
    }

    private static boolean matches(String interacting, String generic) {
        String a = normalize(interacting);
        String b = normalize(generic);
        if (a.length() < 2 || b.length() < 2) return false;
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String pairKey(Slot a, Slot b) {
        String left = a.medicine().id() == null ? "name:" + normalize(a.medicine().displayName()) : a.medicine().id();
        String right = b.medicine().id() == null ? "name:" + normalize(b.medicine().displayName()) : b.medicine().id();
        String startA = DATE_TIME.format(a.startAt());
        String startB = DATE_TIME.format(b.startAt());
        return left.compareTo(right) <= 0 ? left + "|" + right + "|" + startA + "|" + startB
            : right + "|" + left + "|" + startB + "|" + startA;
    }

    private static LocalDate toDate(Object value) {
        if (value == null) return LocalDate.now();
        if (value instanceof LocalDate date) return date;
        if (value instanceof java.sql.Date date) return date.toLocalDate();
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime().toLocalDate();
        if (value instanceof LocalDateTime timestamp) return timestamp.toLocalDate();
        String text = String.valueOf(value);
        return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}