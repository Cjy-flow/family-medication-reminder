package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.repository.ProfileMedicineRepository;
import com.example.medremind.repository.ProfileMedicineRepository.ProfileMedicineRow;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.ReminderRepository.Intake;
import com.example.medremind.repository.ReminderRepository.PlanInventory;
import com.example.medremind.repository.ReminderRepository.TaskRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用药统计、库存估算与报告导出。
 *
 * 口径与日历保持一致：
 * - 一个"剂次"按延后谱系归并，延后不会让应服次数变多；
 * - 跳过不计入依从率分母；
 * - 历史时间点过了判定窗口仍未确认的，按漏服统计。
 *
 * 与日历的差别只有一处：日历逐日展示，这里按区间汇总并给出每盒药的消耗与预计耗尽天数。
 */
@Service
public class StatisticsService {

    private static final int DEFAULT_EXPIRY_DAYS = 30;
    private static final String DISCLAIMER =
        "统计来自已登记的服药记录与计划排期；未登记不代表未服药。剩余量与耗尽天数为估算值，请以实际药盒为准。";

    private static final int WINDOW = 30;
    private final PlanInventoryService stock;
    private final ReminderRepository reminders;
    private final MedicationProfileService profiles;
    private final ProfileMedicineRepository profileMedicines;

    public StatisticsService(ReminderRepository reminders, MedicationProfileService profiles,
                             ProfileMedicineRepository profileMedicines, PlanInventoryService stock) {
        this.stock = stock;
        this.reminders = reminders;
        this.profiles = profiles;
        this.profileMedicines = profileMedicines;
    }

    /* ------------------------------ 有效期预警 ------------------------------ */

    @Transactional(readOnly = true)
    public ReminderDtos.ExpiringResponse expiring(User user, String profileId, Integer withinDays) {
        int days = withinDays == null ? DEFAULT_EXPIRY_DAYS : Math.max(1, Math.min(withinDays, 365));
        String target = resolve(user, profileId);
        if (target == null) return new ReminderDtos.ExpiringResponse(List.of(), days);
        profiles.requirePermission(user, target, "VIEW_REMINDERS");

        String profileName = profiles.list(user).stream()
            .filter(p -> p.id().equals(target)).map(p -> p.displayName()).findFirst().orElse("");

        LocalDate today = LocalDate.now();
        LocalDate limit = today.plusDays(days);
        List<ReminderDtos.ExpiringPlan> items = new ArrayList<>();
        var byPlan = reminders.expiryBoxes(target).stream().collect(java.util.stream.Collectors.groupingBy(
            com.example.medremind.repository.ReminderRepository.ExpiryBox::planId));
        for (PlanInventory inventory : reminders.planInventories(target)) {
            var boxes = byPlan.get(inventory.planId());
            if (boxes == null) {
                if (inventory.expiryDate()==null) continue;
                boxes = List.of(new com.example.medremind.repository.ReminderRepository.ExpiryBox(
                    inventory.planId(),inventory.planId(),inventory.expiryDate(),inventory.remainingQuantity(),inventory.quantityUnit()));
            }
            for (var box : boxes) {
                if (box.quantity()!=null && box.quantity().signum()<=0) continue;
                LocalDate expiry = LocalDate.parse(box.date());
                if (expiry.isAfter(limit)) continue;
                items.add(new ReminderDtos.ExpiringPlan(
                    inventory.planId(), target, profileName, inventory.medicineId(), inventory.medicineName(),
                    inventory.dosageText(), box.date(), (int) ChronoUnit.DAYS.between(today, expiry),
                    box.quantity(),box.unit(),"PLAN",box.recordId()));
            }
        }
        // 档案内药品资料（V38）：没有用药计划也能维护药品与有效期，同样进入 30 天预警。
        // planId 用 "pm-"+id 保证前端 wx:key 唯一；无库存语义，remaining/unit 留空。
        if (profiles.hasPermission(user,target,"VIEW_PROFILE") || profiles.hasPermission(user,target,"MANAGE_PROFILE_MEDICINES"))
            for (ProfileMedicineRow row : profileMedicines.findExpiringByProfile(target, days)) {
            LocalDate expiry = LocalDate.parse(row.expiryDate());
            items.add(new ReminderDtos.ExpiringPlan(
                "pm-" + row.id(), target, profileName, row.medicineId(), row.displayName(),
                null, row.expiryDate(),
                (int) ChronoUnit.DAYS.between(today, expiry),
                null, null,
                "MEDICINE", row.id()));
        }
        items.sort(Comparator.comparingInt(ReminderDtos.ExpiringPlan::daysToExpiry));
        return new ReminderDtos.ExpiringResponse(items, days);
    }

    /* -------------------------------- 统计 -------------------------------- */

    @Transactional(readOnly = true)
    public ReminderDtos.StatisticsResponse statistics(User user, String profileId, String from, String to,
                                                      Integer missedMinutes) {
        LocalDate end = parseDate(to, LocalDate.now());
        LocalDate start = parseDate(from, end.withDayOfMonth(1));
        if (start.isAfter(end)) {
            LocalDate swap = start;
            start = end;
            end = swap;
        }
        String target = resolve(user, profileId);
        if (target == null) {
            return new ReminderDtos.StatisticsResponse(null, "", start.toString(), end.toString(),
                new ReminderDtos.StatisticsSummary(0, 0, 0, 0, 0, 0, null, 0,0,0,0,0,null,null,WINDOW), List.of(), DISCLAIMER);
        }
        profiles.requirePermission(user, target, "VIEW_REMINDERS");

        String profileName = profiles.list(user).stream()
            .filter(p -> p.id().equals(target)).map(p -> p.displayName()).findFirst().orElse("");
        profiles.requirePermission(user, target, "VIEW_MEDICATION_RECORDS");
        // 以任务实际状态为准。扫描延迟时，预警后的 30 分钟内仍属待确认。
        Tally tally = tally(target, start, end);
        List<PlanInventory> inventories = reminders.planInventories(target);
        Map<String, int[]> byPlan = tally.byPlan();

        List<ReminderDtos.PlanConsumption> plans = new ArrayList<>();
        for (PlanInventory inventory : inventories) {
            int[] counts = byPlan.getOrDefault(inventory.planId(), new int[4]);
            plans.add(toConsumption(inventory, counts, tally.amount(inventory.planId()), LocalDate.now()));
        }

        // 有任务但计划已停止/删除的，也要出现在统计里；库存字段为空
        for (Map.Entry<String, int[]> entry : byPlan.entrySet()) {
            if (inventories.stream().anyMatch(i -> i.planId().equals(entry.getKey()))) continue;
            TaskRow sample = tally.samples().get(entry.getKey());
            if (sample == null) continue;
            int[] counts = entry.getValue();
            plans.add(new ReminderDtos.PlanConsumption(entry.getKey(), sample.medicineId(), sample.medicineName(),
                sample.dosageText(), null, null, counts[0], counts[1], counts[2], tally.amount(entry.getKey()).value(),
                null, null, null, null, null, null, null, tally.amount(entry.getKey()).unit,
                tally.amount(entry.getKey()).incomplete, null, null));
        }

        ReminderDtos.StatisticsSummary summary = new ReminderDtos.StatisticsSummary(
            tally.expected(), tally.taken(), tally.missed(), tally.skipped(), tally.pending(),
            tally.activeDays(), tally.rate(), tally.onTime(), tally.late(), tally.early(), tally.partial(),
            tally.unknown(), percent(tally.onTime(), tally.taken()+tally.missed()),
            percent(tally.missed(), tally.taken()+tally.missed()), WINDOW);
        return new ReminderDtos.StatisticsResponse(target, profileName,
            start.toString(), end.toString(), summary, plans, DISCLAIMER);
    }

    /** CSV 报告。带 UTF-8 BOM，Excel 直接双击打开不会把中文显示成乱码。 */
    @Transactional(readOnly = true)
    public String csv(User user, String profileId, String from, String to, Integer missedMinutes) {
        ReminderDtos.StatisticsResponse data = statistics(user, profileId, from, to, missedMinutes);
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append("档案,统计区间,药品,用法,已处理次数,已服次数,漏服次数,跳过次数,区间消耗,剩余数量,库存单位,预计可用天数,有效期,消耗单位,消耗依据,预计首次不足,预计耗尽\n");
        for (ReminderDtos.PlanConsumption plan : data.plans()) {
            csv.append(cell(data.profileName())).append(',')
                .append(cell(data.from() + " 至 " + data.to())).append(',')
                .append(cell(plan.medicineName())).append(',')
                .append(cell(plan.dosageText())).append(',')
                .append(plan.takenDoses() + plan.missedDoses()).append(',')
                .append(plan.takenDoses()).append(',')
                .append(plan.missedDoses()).append(',')
                .append(plan.skippedDoses()).append(',')
                .append(plan.consumed() == null ? "" : plan.consumed().stripTrailingZeros().toPlainString()).append(',')
                .append(plan.remainingQuantity() == null ? "" : plan.remainingQuantity().stripTrailingZeros().toPlainString()).append(',')
                .append(cell(plan.quantityUnit())).append(',')
                .append(plan.daysRemaining() == null ? "" : plan.daysRemaining()).append(',')
                .append(cell(plan.expiryDate())).append(',')
                .append(cell(plan.consumedUnit())).append(',').append(plan.consumptionIncomplete()?"数量缺失或单位不一":"有效记录")
                .append(',').append(java.util.Objects.toString(plan.firstShortDate(),""))
                .append(',').append(java.util.Objects.toString(plan.exhaustedOn(),"")).append('\n');
        }
        var a=data.summary();
        csv.append("\n计划次数,已服含部分,按时,偏晚,偏早,部分服用,时间未知,漏服,跳过,待确认,按时率%,漏服率%,完成率%\n")
            .append(a.expected()).append(',').append(a.taken()).append(',').append(a.onTime()).append(',')
            .append(a.late()).append(',').append(a.early()).append(',').append(a.partial()).append(',')
            .append(a.unknownTime()).append(',').append(a.missed()).append(',').append(a.skipped()).append(',')
            .append(a.pending()).append(',').append(java.util.Objects.toString(a.onTimeRate(),"")).append(',')
            .append(java.util.Objects.toString(a.missedRate(),"")).append(',').append(java.util.Objects.toString(a.adherenceRate(),""))
            .append("\n按时为原计划时点前后").append(WINDOW).append("分钟内完整服用。分母为已服含部分加漏服。\n");
        csv.append('\n').append(cell(data.disclaimer())).append('\n');
        return csv.toString();
    }

    /* ------------------------------- 内部实现 ------------------------------- */

    private static Double percent(int part, int total) {
        return total==0 ? null : Math.round(part*1000.0/total)/10.0;
    }

    private static class Amount {
        String unit;
        BigDecimal total = BigDecimal.ZERO;
        boolean incomplete;
        void add(Intake fact) {
            if (fact==null || fact.amount()==null || fact.unit()==null || fact.unit().isBlank()
                    || (unit!=null && !PlanInventoryService.same(fact.unit(),unit))) {
                incomplete=true;
                return;
            }
            unit=fact.unit();
            total=total.add(fact.amount());
        }
        BigDecimal value() { return incomplete ? null : total; }
    }

    private record Tally(int expected, int taken, int missed, int skipped, int pending, int activeDays,
                         Double rate, Map<String, int[]> byPlan, Map<String, TaskRow> samples,
                         Map<String,Amount> amounts, int onTime, int late, int early, int partial, int unknown) {
        Amount amount(String id) { return amounts.getOrDefault(id,new Amount()); }
    }

    private Tally tally(String profileId, LocalDate from, LocalDate to) {
        List<TaskRow> range = reminders.findTasksBetween(profileId, from.atStartOfDay(),
            to.plusDays(1).atStartOfDay());
        if (range.isEmpty()) {
            return new Tally(0, 0, 0, 0, 0, 0, null, Map.of(), Map.of(), Map.of(),0,0,0,0,0);
        }
        List<String> planIds = range.stream().map(TaskRow::planId).distinct().toList();
        // 谱系根可能落在区间之前：只取区间内的任务会回溯不到根
        List<TaskRow> all = reminders.findTasksOfPlans(planIds);
        Map<String, TaskRow> byId = new HashMap<>();
        all.forEach(task -> byId.put(task.id(), task));

        Map<String, List<TaskRow>> chains = new LinkedHashMap<>();
        for (TaskRow task : all) {
            String rootId = rootId(task, byId);
            chains.computeIfAbsent(rootId, key -> new ArrayList<>()).add(task);
        }

        Map<String, List<TaskRow>> doses = new LinkedHashMap<>();
        for (TaskRow task : range) {
            String rootId = rootId(task, byId);
            List<TaskRow> chain = chains.getOrDefault(rootId, List.of(task));
            doses.putIfAbsent(rootId, chain);
        }

        Map<String, int[]> byPlan = new LinkedHashMap<>();
        Map<String, TaskRow> samples = new LinkedHashMap<>();
        Map<String,Intake> facts = new HashMap<>();
        reminders.intakeFacts(profileId).forEach(r -> facts.putIfAbsent(r.task(),r));
        Map<String,Amount> amounts = new HashMap<>();
        int onTime=0,late=0,early=0,partial=0,unknown=0;
        Set<LocalDate> activeDays = new HashSet<>();
        int expected = 0, taken = 0, missed = 0, skipped = 0, pending = 0;

        for (Map.Entry<String, List<TaskRow>> entry : doses.entrySet()) {
            TaskRow root = byId.get(entry.getKey());
            if (root == null) continue;
            List<TaskRow> chain = entry.getValue();
            LocalDate rootDate = LocalDateTime.parse(root.scheduledAt()).toLocalDate();
            if (rootDate.isBefore(from) || rootDate.isAfter(to)) continue;

            String status = doseStatus(chain);
            if (status == null) continue;
            int[] counts = byPlan.computeIfAbsent(root.planId(), key -> new int[4]);
            samples.putIfAbsent(root.planId(), root);
            switch (status) {
                case "COMPLETED" -> {
                    taken++; counts[0]++;
                    Intake fact=chain.stream().filter(t -> "COMPLETED".equals(t.status()))
                        .map(t -> facts.get(t.id())).filter(java.util.Objects::nonNull).findFirst().orElse(null);
                    amounts.computeIfAbsent(root.planId(), k -> new Amount()).add(fact);
                    LocalDateTime scheduled=LocalDateTime.parse(root.scheduledAt());
                    if (fact==null) unknown++;
                    else if ("PARTIAL".equals(fact.action())) partial++;
                    else if (fact.at()==null) unknown++;
                    else if (fact.at().isAfter(scheduled.plusMinutes(WINDOW))) late++;
                    else if (fact.at().isBefore(scheduled.minusMinutes(WINDOW))) early++;
                    else onTime++;
                }
                case "MISSED" -> { missed++; counts[1]++; }
                case "SKIPPED" -> { skipped++; counts[2]++; }
                default -> { pending++; counts[3]++; }
            }
            if (!"SKIPPED".equals(status)) {
                expected++;
                activeDays.add(rootDate);
            }
        }

        Double rate = (taken + missed) == 0 ? null
            : Math.round(taken * 1000.0 / (taken + missed)) / 10.0;
        return new Tally(expected, taken, missed, skipped, pending, activeDays.size(), rate, byPlan, samples, amounts, onTime,late,early,partial,unknown);
    }

    private ReminderDtos.PlanConsumption toConsumption(PlanInventory inventory, int[] counts, Amount amount,
                                                              LocalDate today) {
        int taken = counts[0];
        BigDecimal dose = inventory.doseAmount() == null ? BigDecimal.ONE : inventory.doseAmount();
        var forecast=stock.reportForecast(inventory.planId(),today);
        BigDecimal remaining = inventory.remainingQuantity();
        if (remaining!=null && inventory.expiryDate()!=null && LocalDate.parse(inventory.expiryDate()).isBefore(today))
            remaining=BigDecimal.ZERO;

        BigDecimal daily = dose.multiply(BigDecimal.valueOf(inventory.timesPerDay()))
            .divide(BigDecimal.valueOf(inventory.intervalDays()), 4, RoundingMode.HALF_UP);
        Integer daysRemaining = null;
        if (remaining != null && inventory.doseAmount()!=null && daily.signum() > 0
            && PlanInventoryService.same(inventory.quantityUnit(),inventory.doseUnit())) {
            daysRemaining = remaining.divide(daily, 0, RoundingMode.FLOOR).intValue();
        }

        Integer daysToExpiry = null;
        if (inventory.expiryDate() != null) {
            daysToExpiry = (int) ChronoUnit.DAYS.between(today, LocalDate.parse(inventory.expiryDate()));
        }

        return new ReminderDtos.PlanConsumption(inventory.planId(), inventory.medicineId(),
            inventory.medicineName(), inventory.dosageText(), inventory.doseAmount(), inventory.doseUnit(),
            taken, counts[1], counts[2], amount.value(), inventory.totalQuantity(), remaining, inventory.quantityUnit(),
            inventory.expiryDate(), daysToExpiry, inventory.doseAmount()==null ? null : daily.setScale(2, RoundingMode.HALF_UP), daysRemaining,
            amount.incomplete ? null : amount.unit, amount.incomplete,
            forecast==null ? null : forecast.first(), forecast==null ? null : forecast.exhaustedOn());
    }

    private static String rootId(TaskRow task, Map<String, TaskRow> byId) {
        String rootId = task.id();
        TaskRow current = task;
        Set<String> seen = new HashSet<>();
        while (current != null && current.sourceTaskId() != null && seen.add(current.id())) {
            TaskRow parent = byId.get(current.sourceTaskId());
            if (parent == null) break;
            rootId = parent.id();
            current = parent;
        }
        return rootId;
    }

    /**
     * 一剂药的最终结论：延后只是把待办挪了时间，谱系根会一直停在 POSTPONED，
     * 真正吃过的是后面那条 COMPLETED 载体。因此终态（已服 / 跳过 / 漏服）必须优先于
     * 中间态——照搬日历"取最需要注意状态"的优先级，会把一剂已吃的药算成延后乃至漏服。
     */
    private static String doseStatus(List<TaskRow> chain) {
        List<String> statuses = chain.stream()
            .filter(node -> !"CANCELLED".equals(node.status()))
            .map(TaskRow::status).toList();
        if (statuses.isEmpty()) return null;
        Map<String, Integer> outcome = Map.of("COMPLETED", 5, "SKIPPED", 4, "MISSED", 3,
            "PENDING", 2, "POSTPONED", 1);
        return statuses.stream().max(Comparator.comparingInt(s -> outcome.getOrDefault(s, 0))).orElse(null);
    }

    private String resolve(User user, String profileId) {
        return (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user) : profileId;
    }

    private static LocalDate parseDate(String value, LocalDate fallback) {
        try {
            return value == null || value.isBlank() ? fallback : LocalDate.parse(value.trim());
        } catch (Exception invalid) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String cell(String value) {
        if (value == null) return "";
        if (value.stripLeading().matches("(?s)^[=+@-].*")) value="'"+value;
        String escaped = value.replace("\"", "\"\"").replace("\n", " ");
        return escaped.contains(",") || escaped.contains("\"") ? "\"" + escaped + "\"" : escaped;
    }
}
