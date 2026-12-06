package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.ReminderRepository.TaskRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用药提醒业务（读取部分）。
 *
 * 这里是"以真实库为准"的实现，字段与规则以 frontend/src/mock/services.js 的提醒实现为契约来源。
 * 与 mock 不一致的地方都在方法注释里标了出来，不做静默偏差。
 */
@Service
public class ReminderService {

    /** 一剂药最多可延后 2 次。上限属于用药安全策略，不放在客户端也不入库做成可配置 */
    private static final int MAX_POSTPONE_TIMES = 2;

    /** 单次延后上限 12 小时。再长就不是"延后"而是改计划了，应当去改服药时间 */
    private static final int MAX_POSTPONE_MINUTES = 720;

    /** 漏服窗口的取值边界，与前端偏好设置的 5~1440 分钟保持一致 */
    private static final int MIN_MISSED_WINDOW_MINUTES = 5;
    private static final int MAX_MISSED_WINDOW_MINUTES = 1440;

    /**
     * 漏服判定窗口的服务端兜底值：档案 id 缺失或偏好服务取不到值时才用。
     * 正常路径一律读档案有效负责人的设置（见 ReminderPreferenceService）。
     */
    private static final int DEFAULT_MISSED_WINDOW_MINUTES = 60;

    /** 「确认服药」窗口：仅本日、且卡片时间点不晚于服务器当前时间 + 120 分钟的剂次可确认。
     *  服务端安全策略，固定 2 小时、以后端为准，不进 application.yml、不注入 Clock。 */
    private static final int CONFIRM_AHEAD_MINUTES = 120;

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final ReminderRepository reminders;
    private final MedicationProfileService profiles;
    private final AuditService audit;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final ReminderPreferenceService prefs;

    public ReminderService(ReminderRepository reminders, MedicationProfileService profiles, AuditService audit,
                           com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                           ReminderPreferenceService prefs) {
        this.reminders = reminders;
        this.profiles = profiles;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.prefs = prefs;
    }

    /**
     * 提醒列表。
     *
     * 只看今天及以后，且不含 CANCELLED：CANCELLED 是"这一剂已经不需要服了"的作废记录，
     * 它必须留在库里（历史服药记录要靠它对齐），但不该出现在待办视图里。
     *
     * profileId 缺省时取当前档案；无论哪一种，都先过一遍可访问判定——
     * 否则这个接口会成为"换个 id 就能读别人档案"的口子。
     */
    @Transactional(readOnly = true)
    public List<ReminderDtos.ReminderItem> list(User user, String profileId, String status) {
        String target = (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user)
            : profileId;
        if (target == null) return List.of();
        profiles.requirePermission(user, target, "VIEW_REMINDERS");

        List<TaskRow> rows = reminders.findTasks(target, blankToNull(status), LocalDate.now().atStartOfDay());
        if (rows.isEmpty()) return List.of();

        // 派生字段（已延后次数、能否取消延后）要看整条谱系，因此把涉及计划的全部任务一起取出来
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(rows.stream().map(TaskRow::planId).distinct().toList()));

        List<ReminderDtos.ReminderItem> result = new ArrayList<>(rows.size());
        for (TaskRow row : rows) {
            result.add(toItem(row, lineage));
        }
        return result;
    }

    /* ------------------------------- 创建 OTC ------------------------------- */

    /** 长期提醒（durationDays 为 0）只生成一个 7 天窗口，而不是一次写下成千上万条任务 */
    private static final int LONG_TERM_WINDOW_DAYS = 7;
    private static final int MAX_INTERVAL_DAYS = 30;
    private static final int MAX_DURATION_DAYS = 365;

    @Transactional
    public ReminderDtos.CreateOtcResponse createOtc(User user, ReminderDtos.CreateOtcRequest req) {
        // 档案必须先过可访问判定，否则这个接口就成了"给别人的档案塞提醒"的口子
        profiles.requirePermission(user, req.profileId(), "ADD_OTC_REMINDER");

        ReminderRepository.MedicineRef medicine = reminders.findPublishedMedicine(req.medicineId());
        if (medicine == null) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在或未发布", HttpStatus.NOT_FOUND);
        }

        /*
         * 特殊管理药品只能来自"医嘱 + 证明复核"。在这里直接拒绝，而不是放行后再提示：
         * 提醒一旦生成，用户就会照着吃——这是最后一道闸，不能靠界面自觉。
         */
        if (medicine.special()) {
            throw new BusinessException("SPECIAL_MEDICINE_REQUIRES_PRESCRIPTION",
                "该药品属于特殊管理药品：不能通过 OTC 入口创建提醒，需要有效医嘱并通过证明复核", HttpStatus.FORBIDDEN);
        }

        if (!"OTC".equals(medicine.categoryType())) throw new BusinessException("PRESCRIPTION_REQUIRES_DOCTOR", "处方药计划请通过医生用药计划码接收", HttpStatus.FORBIDDEN);

        boolean own = profiles.isOwnProfile(user, req.profileId());
        // 给他人档案建提醒必须有明确授权；授权由照护关系承载，撤销后立即失效
        if (!own && !reminders.hasAddOtcAuthorization(req.profileId(), user.getId())) {
            throw new BusinessException("FORBIDDEN", "未获得该档案的「添加 OTC 提醒」授权，无法创建提醒", HttpStatus.FORBIDDEN);
        }

        List<String> times = normalizeTimes(req.times());
        int intervalDays = clamp(req.intervalDays() == null ? 1 : req.intervalDays(), 1, MAX_INTERVAL_DAYS);
        int durationDays = Math.max(0, Math.min(req.durationDays() == null ? 0 : req.durationDays(), MAX_DURATION_DAYS));
        int spanDays = durationDays > 0 ? durationDays : LONG_TERM_WINDOW_DAYS;

        LocalDate today = LocalDate.now();
        LocalDate start = parseDate(req.startDate());
        // 开始日期不能早于今天：往过去补提醒没有意义
        if (start == null || start.isBefore(today)) start = today;
        LocalDate end = start.plusDays(spanDays - 1L);

        ReminderRepository.PlanSpan conflict = reminders.findConflictingPlan(req.profileId(), medicine.id(), start, end);
        if (conflict != null) throw planConflict(conflict);

        String planId = UUID.randomUUID().toString();
        String sourceType = own ? "SELF_OTC" : "GUARDIAN_OTC";
        String dosage = or(blankToNull(req.dosageText()), "按本人填写说明");
        // 频次文案由间隔与时间点数推导，不采纳客户端传值：两处各写一份必然会对不上
        String frequency = frequencyLabel(intervalDays, times.size());

        /*
         * 剂量与库存：
         * - 剂量优先用客户端填的数值；没填就从"1片""半粒"这类文本里取前导数字；
         * - 取不到就留空，统计时按"每次 1 份"计，不假装知道规格；
         * - 库存只在用户登记了总数时才计算剩余，初始剩余 = 总数。
         */
        java.math.BigDecimal doseAmount = validQuantity(req.doseAmount(), "单次剂量")
            .orElseGet(() -> parseDoseAmount(dosage));
        String doseUnit = or(blankToNull(req.doseUnit()), parseDoseUnit(dosage));
        java.math.BigDecimal totalQuantity = validQuantity(req.totalQuantity(), "药盒数量").orElse(null);
        String quantityUnit = or(blankToNull(req.quantityUnit()), doseUnit);
        LocalDate expiry = parseExpiryDate(req.expiryDate());

        reminders.insertPlan(planId, req.profileId(), medicine.id(), sourceType, user.getId(),
            dosage, doseAmount, doseUnit, frequency, totalQuantity, totalQuantity, quantityUnit,
            scheduleRule(times, intervalDays, durationDays), start, end, expiry);

        List<String> touched = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        String actorRole = actorRole(user);
        for (int offset = 0; offset < spanDays; offset += intervalDays) {
            LocalDate date = start.plusDays(offset);
            for (String time : times) {
                LocalDateTime at = LocalDateTime.of(date, LocalTime.parse(time));
                /*
                 * 已经过点的时刻：提醒本身还不存在就已经过去了，如实记为"跳过"而不是"待服药"。
                 * 记成待办会让用户一进来就看到一条永远补不上的欠账，还会被计入待服次数。
                 */
                boolean past = !at.isAfter(now);
                String taskId = reminders.upsertTask(planId, at, past ? "SKIPPED" : "PENDING");
                touched.add(taskId);
                if (past) {
                    // 追加一条事实记录，保持"记录 = 实际发生的事"这条口径
                    reminders.insertRecord(UUID.randomUUID().toString(), taskId, "SKIPPED",
                        medicine.displayName(), user.getId(), actorRole, "创建计划时该时间点已过");
                }
            }
        }

        audit.record(user, "REMINDER_CREATE_OTC", "用药提醒", planId, "SUCCESS",
            Map.of("profileId", req.profileId(), "medicineName", medicine.displayName(),
                "frequency", frequency, "startDate", start.toString(), "durationDays", durationDays));

        return new ReminderDtos.CreateOtcResponse(planId, itemsOf(planId, touched));
    }

    /* ------------------------------- 服药动作 ------------------------------- */

    @Transactional
    public ReminderDtos.ActionResult act(User user, String taskId, ReminderDtos.ActionRequest req) {
        TaskRow task = reminders.findTaskById(taskId);
        if (task == null) throw notFound();
        profiles.requirePermission(user, task.profileId(), "CONFIRM_MEDICATION");

        // 已确认过的剂次不能被第二次覆盖：记录是追加式事实，改掉它等于篡改已发生的事
        if ("COMPLETED".equals(task.status())) {
            throw new BusinessException("ALREADY_RECORDED", "该提醒已记录过服药，不能重复记录", HttpStatus.CONFLICT);
        }
        if ("CANCELLED".equals(task.status())) {
            throw new BusinessException("TASK_CANCELLED", "该提醒已被取消，无法记录", HttpStatus.CONFLICT);
        }

        String action = req.action() == null ? "" : req.action().trim().toUpperCase();
        // 自动标记落库后只能补记已服药；TAKEN/PARTIAL 是补记出口，不受此守卫限制
        if ("MISSED".equals(task.status()) && !("TAKEN".equals(action) || "PARTIAL".equals(action))) {
            throw new BusinessException("MISSED_CAN_ONLY_BE_MADE_UP",
                "该剂已被记为漏服，只能补记已服药，不能改为其他状态", HttpStatus.CONFLICT);
        }
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(List.of(task.planId())));
        List<TaskRow> chain = lineage.chain(task);
        TaskRow root = chain.get(0);
        String actorRole = actorRole(user);

        return switch (action) {
            case "TAKEN", "PARTIAL" -> {
                // 已被系统标记为漏服的剂次是"补记"，不受 2 小时窗口限制：
                // 否则昨天被自动标记的剂次永远补不了。补记只追加一条 TAKEN 记录，原 MISSED 保留。
                boolean makingUpMissed = "MISSED".equals(task.status());
                if (!makingUpMissed
                        && !confirmAllowed(task.scheduledAt(), LocalDateTime.now(), CONFIRM_AHEAD_MINUTES)) {
                    throw new BusinessException("CONFIRM_OUT_OF_WINDOW",
                        "该提醒暂不可确认：只能确认今天、且时间点在未来 2 小时内或已过的用药提醒",
                        HttpStatus.CONFLICT);
                }
                // PARTIAL 与 TAKEN 在任务状态上都记为已服用，差别只在记录里的 action——
                // "吃了一半"这件事需要留下，但不需要让任务状态变成第三种。
                reminders.updateTaskStatus(task.id(), "COMPLETED", null);
                // 库存按"确认了一次服药"扣减；没登记数量的计划这条语句不会改到行
                reminders.consumePlanDose(task.planId());
                yield result(task.id(), action, req.note(), task, user, actorRole, null);
            }
            case "MISSED" -> {
                reminders.updateTaskStatus(task.id(), "MISSED", null);
                yield result(task.id(), "MISSED", req.note(), task, user, actorRole, null);
            }
            case "SKIPPED" -> {
                reminders.updateTaskStatus(task.id(), "SKIPPED", null);
                yield result(task.id(), "SKIPPED", req.note(), task, user, actorRole, null);
            }
            case "POSTPONED" -> postpone(user, req, task, chain, root, actorRole);
            default -> throw new BusinessException("UNSUPPORTED_ACTION", "不支持的服药操作", HttpStatus.BAD_REQUEST);
        };
    }

    /**
     * 延后：不是改时间，而是把原任务置为 POSTPONED、另生成一条新任务指向它。
     *
     * 为什么不用"改时间"实现：改时间会让"原本该在 08:00 吃、后来推到 08:30"这段历史消失，
     * 而这恰恰是家属和医生最需要看到的偏差。原任务保留 + 新任务承载，两者都在。
     */
    private ReminderDtos.ActionResult postpone(User user, ReminderDtos.ActionRequest req, TaskRow task,
                                               List<TaskRow> chain, TaskRow root, String actorRole) {
        int postponeCount = countPostpones(chain, root);
        if (postponeCount >= MAX_POSTPONE_TIMES) {
            throw new BusinessException("POSTPONE_LIMIT_REACHED",
                "该提醒已延后 " + MAX_POSTPONE_TIMES + " 次，请确认服药或标记漏服", HttpStatus.CONFLICT);
        }

        int minutes = clamp(req.postponeMinutes() == null ? 30 : req.postponeMinutes(), 1, MAX_POSTPONE_MINUTES);
        LocalDateTime origin = parse(root.scheduledAt());
        LocalDateTime now = LocalDateTime.now();
        if (origin == null) throw new BusinessException("INVALID_TASK_TIME", "该提醒的时间不合法", HttpStatus.CONFLICT);

        /*
         * 漏服窗口的起点恒为**谱系根的原定时间**，不随延后往后滚。
         * 若以当前任务时间为起点，用户每次延后都会把窗口一起推后，
         * 于是"最多 2 次"形同虚设，可以无限往外挪。
         */
        int windowMinutes = missedWindowMinutes(task.profileId());
        LocalDateTime deadline = origin.plusMinutes(windowMinutes);
        LocalDateTime taskAt = parse(task.scheduledAt());
        if (taskAt == null) throw new BusinessException("INVALID_TASK_TIME", "该提醒的时间不合法", HttpStatus.CONFLICT);

        /*
         * 延后的锚点是"当前时间"与"这一剂的原定时间"里较晚的那个。
         *
         * 直接写 now + minutes 是错的：对一个尚未到点的剂次，"延后"反而会把它**提前**。
         * 那不只是语义别扭——两次快速连按会算出同一个目标时刻，落库时两者撞上
         * uk_plan_schedule 唯一键，"先查后写"的复活逻辑就会把新载体指向它自己，
         * 谱系因此断开，连"已延后几次"都数不出来，上限形同虚设。
         * 取较晚者之后，目标时刻必然晚于当前时刻，上面这些问题一并消失。
         *
         * 另外截断到秒：MySQL 的 DATETIME 默认精度只到秒，带纳秒的值写进去会被静默截断，
         * 而落库前那一次"按时刻查一下"就再也匹配不到该行，等于白查。
         */
        LocalDateTime anchor = now.isAfter(taskAt) ? now : taskAt;
        LocalDateTime target = anchor.plusMinutes(minutes).withNano(0);
        if (target.isAfter(deadline)) {
            long left = java.time.Duration.between(now, deadline).toMinutes();
            throw new BusinessException("POSTPONE_OUT_OF_WINDOW",
                "延后不能超过 " + deadline.format(HM) + "（漏服判定窗口），本剂最多还可延后 "
                    + Math.max(0, left) + " 分钟", HttpStatus.CONFLICT);
        }

        /*
         * 作废谱系里其它**仍待服**的载体：一剂药同时只能有一个待办，否则列表里会出现两条。
         *
         * 只作废 PENDING，不能连 POSTPONED 一起作废：
         * 那些是"这一剂曾经被延后过"的锚点，它们承载着 postponed_until 这段事实。
         * 一开始我顺手把 POSTPONED 也纳入作废范围，结果是第二次延后把根任务取消掉，
         * 于是"取消延后"再也找不到 POSTPONED 的根，直接报 409——功能之间互相踩。
         */
        reminders.cancelTasksExcept(chain.stream().map(TaskRow::id).toList(), task.id(), "PENDING");
        reminders.updateTaskStatus(task.id(), "POSTPONED", target);
        String newTaskId = reminders.upsertCarrierTask(task.planId(), target, task.id());

        // 记录挂在**原任务**上：这一剂的原定时间才是事实，新任务只是它的延伸
        String recordId = UUID.randomUUID().toString();
        reminders.insertRecord(recordId, task.id(), "POSTPONED", task.medicineName(), user.getId(), actorRole,
            blankToNull(req.note()));

        audit.record(user, "REMINDER_POSTPONE", "用药提醒", task.id(), "SUCCESS",
            Map.of("medicineName", task.medicineName(), "minutes", minutes, "targetAt", target.toString()));

        return new ReminderDtos.ActionResult(
            itemOf(task.id()), recordOf(recordId), itemOf(newTaskId));
    }

    /* ------------------------------ 取消延后 ------------------------------ */

    /**
     * 取消延后：把这一剂恢复到原定时间，并作废延后产生的载体。
     *
     * 刻意**不写服药记录**：这不是一次服药行为，只是一次计划调整。
     * 若在此写记录，服药记录里会混进"用户没吃、只是撤销了延后"的条目，
     * 而这张表的语义是"实际发生了什么"。
     */
    @Transactional
    public ReminderDtos.CancelPostponeResult cancelPostpone(User user, String taskId, Integer missedMinutes) {
        TaskRow task = reminders.findTaskById(taskId);
        if (task == null) throw notFound();
        profiles.requirePermission(user, task.profileId(), "CONFIRM_MEDICATION");

        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(List.of(task.planId())));
        List<TaskRow> chain = lineage.chain(task);
        TaskRow root = chain.get(0);

        if (!"POSTPONED".equals(root.status())) {
            throw new BusinessException("NOT_POSTPONED", "这一剂的原始任务不是延后状态，无法恢复", HttpStatus.CONFLICT);
        }

        LocalDateTime now = LocalDateTime.now();
        int windowMinutes = missedWindowMinutes(task.profileId());
        LocalDateTime origin = parse(root.scheduledAt());
        if (origin != null && now.isAfter(origin.plusMinutes(windowMinutes))) {
            throw new BusinessException("CANCEL_OUT_OF_WINDOW",
                "已超过漏服判定窗口（" + origin.plusMinutes(windowMinutes).format(HM)
                    + "），取消延后会变成一剂过期欠账", HttpStatus.CONFLICT);
        }

        List<String> cancelled = new ArrayList<>();
        for (TaskRow node : chain) {
            if (node.id().equals(root.id())) continue;
            if ("PENDING".equals(node.status()) || "POSTPONED".equals(node.status())) {
                cancelled.add(timeText(node.scheduledAt()));
            }
        }
        reminders.cancelTasksExcept(chain.stream().map(TaskRow::id).toList(), root.id(), "PENDING", "POSTPONED");
        reminders.updateTaskStatus(root.id(), "PENDING", null);

        audit.record(user, "REMINDER_POSTPONE_CANCEL", "用药提醒", root.id(), "SUCCESS",
            Map.of("medicineName", root.medicineName(), "cancelled", cancelled));

        return new ReminderDtos.CancelPostponeResult(
            itemOf(root.id()), root.scheduledAt(), cancelled.stream().sorted().toList());
    }

    /* ------------------------------- 公共装配 ------------------------------- */

    private ReminderDtos.ActionResult result(String taskId, String action, String note, TaskRow task,
                                             User user, String actorRole, String newTaskId) {
        String recordId = UUID.randomUUID().toString();
        reminders.insertRecord(recordId, taskId, action, task.medicineName(), user.getId(), actorRole, blankToNull(note));
        return new ReminderDtos.ActionResult(itemOf(taskId), recordOf(recordId),
            newTaskId == null ? null : itemOf(newTaskId));
    }

    /** 按 id 重新读取并装配，保证返回值与列表接口的字段完全一致 */
    private ReminderDtos.ReminderItem itemOf(String taskId) {
        TaskRow row = reminders.findTaskById(taskId);
        if (row == null) return null;
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(List.of(row.planId())));
        return toItem(row, lineage);
    }

    private List<ReminderDtos.ReminderItem> itemsOf(String planId, List<String> taskIds) {
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(List.of(planId)));
        List<ReminderDtos.ReminderItem> items = new ArrayList<>();
        for (String id : taskIds) {
            TaskRow row = lineage.byId.get(id);
            if (row != null) items.add(toItem(row, lineage));
        }
        return items;
    }

    private ReminderDtos.MedicationRecordView recordOf(String recordId) {
        ReminderRepository.RecordRow row = reminders.findRecordView(recordId);
        if (row == null) return null;
        return new ReminderDtos.MedicationRecordView(row.id(), row.reminderTaskId(), row.profileId(),
            row.medicineName(), row.action(), row.actorName(), row.actorRole(), row.actualAt(), row.note(),
            row.profileName());
    }

    private static int countPostpones(List<TaskRow> chain, TaskRow root) {
        return (int) chain.stream()
            .filter(node -> !node.id().equals(root.id()))
            .filter(node -> !"CANCELLED".equals(node.status()))
            .count();
    }

    /** 冲突提示必须说清"哪条计划在冲突、怎么改"，只说"不能创建"等于把人堵死在这 */
    private static BusinessException planConflict(ReminderRepository.PlanSpan span) {
        return new BusinessException("PLAN_CONFLICT",
            "同一药品在同一时间段只能有一条计划：该档案已有「" + span.medicineName() + "」（"
                + span.frequencyText() + "，" + dayText(span.startDate()) + " 至 " + dayText(span.endDate()) + "）",
            HttpStatus.CONFLICT);
    }

    private static BusinessException notFound() {
        return new BusinessException("REMINDER_NOT_FOUND", "该提醒不存在或你没有访问权限", HttpStatus.NOT_FOUND);
    }

    private static String dayText(String date) {
        if (date == null || date.length() < 10) return date;
        return Integer.parseInt(date.substring(5, 7)) + " 月 " + Integer.parseInt(date.substring(8, 10)) + " 日";
    }

    private static String timeText(String iso) {
        LocalDateTime at = parse(iso);
        return at == null ? iso : at.format(HM);
    }

    private static String actorRole(User user) {
        return user.getRoles().stream().map(Role::getCode).sorted().findFirst().orElse("USER");
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 漏服判定窗口统一读档案有效负责人的偏好；请求里的 missedMinutes 仅为兼容旧客户端保留 */
    private int missedWindowMinutes(String profileId) {
        if (profileId == null || profileId.isBlank()) return DEFAULT_MISSED_WINDOW_MINUTES;
        return clamp(prefs.autoMinutesForProfile(profileId), MIN_MISSED_WINDOW_MINUTES, MAX_MISSED_WINDOW_MINUTES);
    }

    private static List<String> normalizeTimes(List<String> times) {
        if (times == null || times.isEmpty()) {
            throw new BusinessException("TIMES_REQUIRED", "请至少选择一个服药时间", HttpStatus.BAD_REQUEST);
        }
        List<String> cleaned = new ArrayList<>();
        for (String raw : times) {
            String value = raw == null ? "" : raw.trim();
            // 只接受 HH:mm。不校验的话脏值会一路写进 DATETIME，报错点会离现场很远
            if (!value.matches("^\\d{1,2}:\\d{2}$")) {
                throw new BusinessException("INVALID_TIME", "服药时间格式应为 HH:mm", HttpStatus.BAD_REQUEST);
            }
            String normalized = LocalTime.parse(value).format(HM);
            if (!cleaned.contains(normalized)) cleaned.add(normalized);
        }
        cleaned.sort(String::compareTo);
        return cleaned;
    }

    /** 时间点与间隔一起写进 schedule_rule；值都是校验过的 HH:mm 与整数，不含需要转义的字符 */
    private static String scheduleRule(List<String> times, int intervalDays, int durationDays) {
        return "{\"times\":[" + times.stream().map(t -> "\"" + t + "\"").reduce((a, b) -> a + "," + b).orElse("")
            + "],\"intervalDays\":" + intervalDays + ",\"durationDays\":" + durationDays + "}";
    }

    /** 与前端 utils/format.js 的 frequencyLabel 保持同一套说法，否则同一个计划在两处显示会不同 */
    private static String frequencyLabel(int intervalDays, int timesPerDay) {
        if (intervalDays <= 1) return "每日 " + timesPerDay + " 次";
        return (intervalDays == 2 ? "隔日" : "每 " + intervalDays + " 天") + " " + timesPerDay + " 次";
    }

    private static LocalDate parseDate(String value) {
        try {
            return value == null || value.isBlank() ? null : LocalDate.parse(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 有效期必须严格解析。
     *
     * 和开始日期不同：开始日期写错可以回退到今天，有效期写错会被静默忽略，
     * 用户以为登记了、系统却不会预警——这种"看起来生效了"的失败最难发现。
     */
    private static LocalDate parseExpiryDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (Exception invalid) {
            throw new BusinessException("INVALID_EXPIRY_DATE", "有效期格式应为 yyyy-MM-dd", HttpStatus.BAD_REQUEST);
        }
    }

    private static Optional<BigDecimal> validQuantity(BigDecimal value, String label) {
        if (value == null) return Optional.empty();
        if (value.signum() <= 0 || value.compareTo(new BigDecimal("100000")) > 0) {
            throw new BusinessException("INVALID_QUANTITY", label + "必须大于 0 且不超过 100000",
                HttpStatus.BAD_REQUEST);
        }
        return Optional.of(value.setScale(2, RoundingMode.HALF_UP));
    }

    /** 从"1片""每次 0.5 粒"里取单次剂量；取不到返回 null，不猜 */
    private static BigDecimal parseDoseAmount(String dosageText) {
        if (dosageText == null) return null;
        Matcher matcher = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(dosageText);
        if (!matcher.find()) return null;
        try {
            BigDecimal amount = new BigDecimal(matcher.group(1));
            return amount.signum() > 0 && amount.compareTo(new BigDecimal("1000")) <= 0 ? amount : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String parseDoseUnit(String dosageText) {
        if (dosageText == null) return null;
        Matcher matcher = Pattern.compile("\\d+(?:\\.\\d+)?\\s*([\\u4e00-\\u9fa5A-Za-z]{1,4})").matcher(dosageText);
        return matcher.find() ? matcher.group(1) : null;
    }

    /* ------------------------------- 计划级操作 ------------------------------- */

    /**
     * 计划级写操作的统一前置。
     *
     * 三关缺一不可：可访问、未删除、来源必须是 OTC。
     * 医嘱来源的计划不能在提醒模块里改——那会让"医嘱内容"和"实际提醒"悄悄不一致，
     * 而医嘱是有医生签名的，绕过它直接改提醒等于架空了那条流程。
     */
    private ReminderRepository.PlanRef editablePlan(User user, String planId) {
        return editablePlan(user, planId, "EDIT_OWN_REMINDER");
    }

    private ReminderRepository.PlanRef editablePlan(User user, String planId, String permission) {
        ReminderRepository.PlanRef plan = reminders.findPlan(planId);
        if (plan == null) {
            throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划不存在", HttpStatus.NOT_FOUND);
        }
        profiles.requirePermission(user, plan.profileId(), permission);
        if (plan.deletedAt() != null) {
            throw new BusinessException("PLAN_DELETED", "该用药计划已删除，不能再修改", HttpStatus.CONFLICT);
        }
        if (!"SELF_OTC".equals(plan.sourceType()) && !"GUARDIAN_OTC".equals(plan.sourceType())) {
            throw new BusinessException("PLAN_NOT_EDITABLE", "来自医嘱的提醒不能直接修改，请由医生改版医嘱", HttpStatus.FORBIDDEN);
        }
        boolean own = profiles.isOwnProfile(user, plan.profileId());
        if (!own && !user.getId().equals(plan.createdBy())) {
            throw new BusinessException("FORBIDDEN", "只能修改或删除本人创建的提醒", HttpStatus.FORBIDDEN);
        }
        return plan;
    }

    @Transactional
    public ReminderDtos.UpdatePlanMedicineResponse updatePlanMedicine(User user, String planId, String medicineId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId);
        if (medicineId == null || medicineId.isBlank()) {
            throw new BusinessException("MEDICINE_REQUIRED", "请选择药品", HttpStatus.BAD_REQUEST);
        }
        // 没换药就直接返回，不写审计：否则审计里会堆满"点了保存但选的是同一个药"
        if (medicineId.equals(plan.medicineId())) {
            return new ReminderDtos.UpdatePlanMedicineResponse(planId, false, plan.medicineName(), plan.medicineName());
        }
        ReminderRepository.MedicineRef medicine = reminders.findPublishedMedicine(medicineId);
        if (medicine == null) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在或未发布", HttpStatus.NOT_FOUND);
        }
        // 与创建时同一条规则：特殊管理药品只能来自医嘱 + 证明复核，不能靠"改计划"绕进去
        if (medicine.special()) {
            throw new BusinessException("SPECIAL_MEDICINE_REQUIRES_PRESCRIPTION",
                "特殊管理药品不能通过修改计划加入，请走医嘱流程", HttpStatus.FORBIDDEN);
        }

        if (!"OTC".equals(medicine.categoryType())) throw new BusinessException("PRESCRIPTION_REQUIRES_DOCTOR", "不能将自主录入计划更换为处方药，请通过医生用药计划码接收", HttpStatus.FORBIDDEN);

        reminders.updatePlanMedicine(planId, medicineId);
        audit.record(user, "REMINDER_PLAN_MEDICINE_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("from", plan.medicineName(), "to", medicine.displayName()));

        return new ReminderDtos.UpdatePlanMedicineResponse(planId, true, medicine.displayName(), plan.medicineName());
    }

    @Transactional
    public ReminderDtos.DeletePlanResult deletePlan(User user, String planId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "DELETE_OWN_REMINDER");

        // 先落删除标记，再处理任务：即便后续步骤出错，计划也不会停留在"看起来还在用"的状态
        reminders.softDeletePlan(planId);
        int cancelled = reminders.cancelPendingTasksOfPlan(planId);

        /*
         * 已处理过的剂次原样保留，并在审计里逐个列出。
         * 删除计划不该抹掉"已经发生的事"：那些记录是事实，
         * 而且前端要靠它们继续显示"计划已删除"的残留条目。
         */
        List<String> keptFacts = new ArrayList<>();
        for (TaskRow row : reminders.findTasksOfPlans(List.of(planId))) {
            if ("COMPLETED".equals(row.status()) || "MISSED".equals(row.status()) || "SKIPPED".equals(row.status())) {
                keptFacts.add(row.scheduledAt().replace('T', ' ').substring(0, 16));
            }
        }

        audit.record(user, "REMINDER_PLAN_DELETE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "cancelled", cancelled, "kept", keptFacts.size()));

        return new ReminderDtos.DeletePlanResult(planId, true, plan.medicineName(), cancelled, keptFacts);
    }

    /* ------------------------------ 暂停与恢复 ------------------------------ */

    /**
     * 暂停计划：提醒配置保留，只是不再到点提醒。
     *
     * 与"停止计划"（软删除，不可恢复）是两个层级：暂停面向"这几天不想被提醒、
     * 过几天继续吃"的场景。暂停只作废**未来**的待服剂次——已经过了时间点还没确认
     * 的剂次原样保留，漏服补提醒照常工作，暂停不能成为逃避补记的开关。
     */
    @Transactional
    public ReminderDtos.PausePlanResult pausePlan(User user, String planId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "EDIT_OWN_REMINDER");
        if (!reminders.isReminderEnabled(planId)) {
            throw new BusinessException("PLAN_NOT_ENABLED", "该计划尚未开启提醒，无需暂停", HttpStatus.CONFLICT);
        }
        if (plan.pausedAt() != null) {
            throw new BusinessException("PLAN_ALREADY_PAUSED", "该计划已处于暂停状态", HttpStatus.CONFLICT);
        }
        reminders.pausePlan(planId);
        int cancelled = reminders.cancelFuturePendingTasks(planId);

        audit.record(user, "REMINDER_PLAN_PAUSE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "cancelled", cancelled));
        return new ReminderDtos.PausePlanResult(planId, plan.medicineName(), cancelled);
    }

    /**
     * 恢复计划：清掉暂停标记，再按排期规则重算。
     *
     * 时刻优先读 schedule_rule——暂停时未来的剂次全部作废，从任务反推会得到空列表，
     * 把用户的三个服药时间变成兜底的 8:00 就成了事故。规则读不到时才退回任务反推。
     * 暂停期间错过的剂次会由 reconcile 记为"跳过"而不是"漏服"：用户主动暂停不算依从性差。
     */
    @Transactional
    public ReminderDtos.ResumePlanResult resumePlan(User user, String planId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "EDIT_OWN_REMINDER");
        if (plan.pausedAt() == null) {
            throw new BusinessException("PLAN_NOT_PAUSED", "该计划未暂停，无需恢复", HttpStatus.CONFLICT);
        }
        if (!reminders.isReminderEnabled(planId)) {
            throw new BusinessException("PLAN_NOT_ENABLED", "该计划尚未开启提醒", HttpStatus.CONFLICT);
        }
        reminders.clearPausedAt(planId);

        List<TaskRow> all = reminders.findTasksOfPlans(List.of(planId));
        ReminderRepository.PlanSchedule schedule = reminders.findPlanSchedule(planId);
        List<String> times = timesFromRule(planId);
        int intervalDays;
        int durationDays;
        LocalDate start;
        if (!all.isEmpty()) {
            TaskRow sample = all.get(0);
            if (times.isEmpty()) times = timesOf(all);
            intervalDays = sample.intervalDays() == null ? 1 : sample.intervalDays();
            durationDays = durationOf(sample);
            start = orToday(sample.startDate());
        } else {
            // 只保存、从未排期的计划也可能走到这里：从计划本身读回规则，而不是当成"没有提醒"
            intervalDays = ruleInt(schedule == null ? null : schedule.scheduleRule(), "intervalDays", 1);
            durationDays = scheduleDuration(schedule);
            start = orToday(schedule == null ? null : schedule.startDate());
        }
        if (times.isEmpty()) {
            throw new BusinessException("PLAN_SCHEDULE_INCOMPLETE", "该计划缺少服药时间，无法恢复提醒", HttpStatus.CONFLICT);
        }

        Reconcile reconcile = reconcile(user, plan, times, intervalDays, durationDays, start, "恢复计划");

        audit.record(user, "REMINDER_PLAN_RESUME", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "added", reconcile.added(),
                "restored", reconcile.restored(), "skipped", reconcile.keptFacts().size()));
        return new ReminderDtos.ResumePlanResult(planId, plan.medicineName(),
            reconcile.added(), reconcile.restored(), reconcile.keptFacts().size());
    }

    /**
     * 开启保存时选择了"暂不提醒"的计划。
     *
     * 与恢复暂停计划的区别只在入口：这里没有暂停标记，也没有历史剂次，
     * 直接用 schedule_rule 从计划开始日排期；已过去的时刻记为跳过，不产生漏服。
     */
    @Transactional
    public ReminderDtos.ResumePlanResult enablePlan(User user, String planId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "EDIT_OWN_REMINDER");
        if (reminders.isReminderEnabled(planId)) {
            throw new BusinessException("PLAN_ALREADY_ENABLED", "该计划已开启提醒", HttpStatus.CONFLICT);
        }
        ReminderRepository.PlanSchedule schedule = reminders.findPlanSchedule(planId);
        LocalDate start = orToday(schedule == null ? null : schedule.startDate());
        int durationDays = scheduleDuration(schedule);
        if (start.plusDays(durationDays - 1L).isBefore(LocalDate.now())) {
            throw new BusinessException("PLAN_ENDED", "该计划的疗程已结束，不能再开启提醒", HttpStatus.CONFLICT);
        }
        List<String> times = timesFromRule(planId);
        if (times.isEmpty()) {
            throw new BusinessException("PLAN_SCHEDULE_INCOMPLETE", "该计划缺少服药时间，无法开启提醒", HttpStatus.CONFLICT);
        }
        int intervalDays = ruleInt(schedule == null ? null : schedule.scheduleRule(), "intervalDays", 1);

        reminders.setReminderEnabled(planId, true);
        Reconcile reconcile = reconcile(user, plan, times, intervalDays, durationDays, start, "开启提醒");

        audit.record(user, "REMINDER_PLAN_ENABLE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "added", reconcile.added(),
                "restored", reconcile.restored(), "skipped", reconcile.keptFacts().size()));
        return new ReminderDtos.ResumePlanResult(planId, plan.medicineName(),
            reconcile.added(), reconcile.restored(), reconcile.keptFacts().size());
    }

    /** 从 schedule_rule 读整数配置；缺失或非法时用调用方给的兜底值 */
    private int ruleInt(String rule, String key, int fallback) {
        if (rule == null || rule.isBlank() || "null".equals(rule)) return fallback;
        try {
            Map<?, ?> parsed = objectMapper.readValue(rule, Map.class);
            Object value = parsed.get(key);
            if (value instanceof Number number && number.intValue() > 0) return number.intValue();
        } catch (Exception ignored) {
            // 脏规则不应阻断开启提醒：后面还有起止日期与默认值兜底
        }
        return fallback;
    }

    /** 计划疗程：优先读 schedule_rule，其次用起止日期反推，最后按旧数据的 7 天窗口兜底 */
    private int scheduleDuration(ReminderRepository.PlanSchedule schedule) {
        if (schedule == null) return LONG_TERM_WINDOW_DAYS;
        int fromRule = ruleInt(schedule.scheduleRule(), "durationDays", 0);
        if (fromRule > 0) return fromRule;
        LocalDate start = parseDate(schedule.startDate());
        LocalDate end = parseDate(schedule.endDate());
        if (start != null && end != null && !end.isBefore(start)) {
            return (int) (end.toEpochDay() - start.toEpochDay()) + 1;
        }
        return LONG_TERM_WINDOW_DAYS;
    }

    /** 从 schedule_rule 读回时间点；规则缺失、为空或格式异常时返回空列表，由调用方退回任务反推 */
    private List<String> timesFromRule(String planId) {
        String rule = reminders.planRule(planId);
        if (rule == null || rule.isBlank() || "null".equals(rule)) return List.of();
        try {
            Map<?, ?> parsed = objectMapper.readValue(rule, Map.class);
            if (parsed.get("times") instanceof List<?> list && !list.isEmpty()) {
                return normalizeTimes(list.stream().map(String::valueOf).toList());
            }
        } catch (Exception ignored) {
            // 规则缺失/脏时间（normalizeTimes 会抛参数异常）：一并走兜底路径，
            // 恢复功能不该因为一条旧数据而失败；正常入口写规则前都经过校验
        }
        return List.of();
    }

    /* ------------------------------- 服药记录 ------------------------------- */

    @Transactional(readOnly = true)
    public List<ReminderDtos.MedicationRecordView> listRecords(User user, String profileId) {
        String target = (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user)
            : profileId;
        if (target == null) return List.of();
        profiles.requirePermission(user, target, "VIEW_MEDICATION_RECORDS");

        List<ReminderDtos.MedicationRecordView> views = new ArrayList<>();
        for (ReminderRepository.RecordRow row : reminders.findRecords(target)) {
            views.add(new ReminderDtos.MedicationRecordView(row.id(), row.reminderTaskId(), row.profileId(),
                row.medicineName(), row.action(), row.actorName(), row.actorRole(), row.actualAt(), row.note(),
                row.profileName()));
        }
        return views;
    }

    /* ---------------------------- 修改时间与周期 ---------------------------- */

    /**
     * 改单条提醒的时间，可同时改剂量。
     *
     * 剂量落在**计划**上：同一个计划里出现两种剂量本身就是数据问题，
     * 所以这里改剂量等于改整个计划——这一点与 mock 不同（mock 把剂量冗余在每条任务上），
     * 前端目前只在"改这一条"的界面里用到它，行为上等价。
     */
    @Transactional
    public ReminderDtos.UpdateTaskResponse updateTask(User user, String taskId, ReminderDtos.UpdateTaskRequest req) {
        TaskRow task = reminders.findTaskById(taskId);
        if (task == null) throw notFound();
        ReminderRepository.PlanRef plan = editablePlan(user, task.planId());

        if ("COMPLETED".equals(task.status())) {
            throw new BusinessException("ALREADY_RECORDED", "该提醒已记录过服药，不能再改时间", HttpStatus.CONFLICT);
        }
        if ("CANCELLED".equals(task.status())) {
            throw new BusinessException("TASK_CANCELLED", "该提醒已被取消，不能再改时间", HttpStatus.CONFLICT);
        }

        List<String> changes = new ArrayList<>();
        LocalDateTime current = parse(task.scheduledAt());
        String time = blankToNull(req.time());
        if (time != null && current != null) {
            LocalDateTime next = LocalDateTime.of(current.toLocalDate(), LocalTime.parse(normalizeTimes(List.of(time)).get(0)));
            if (!next.equals(current)) {
                /*
                 * 连已作废的行一起查。唯一键 uk_plan_schedule 不排除 CANCELLED，
                 * UPDATE 撞到它同样是数据库层的错误——只查"在用行"的检查拦不住，
                 * 用户会看到"数据已存在或与现有记录冲突"，完全不知所云。
                 */
                if (reminders.taskExistsAt(plan.id(), next)) {
                    throw new BusinessException("TIME_TAKEN", "该时间点已存在一条记录，请选择其它时间", HttpStatus.CONFLICT);
                }
                reminders.updateTaskSchedule(task.id(), next);
                changes.add("服药时间：" + current.format(HM) + " → " + next.format(HM));
            }
        }
        String dosage = blankToNull(req.dosageText());
        if (dosage != null && !dosage.equals(task.dosageText())) {
            reminders.updatePlanDosage(plan.id(), dosage);
            changes.add("剂量：" + task.dosageText() + " → " + dosage);
        }

        if (changes.isEmpty()) {
            return new ReminderDtos.UpdateTaskResponse(itemOf(task.id()), false, List.of());
        }
        audit.record(user, "REMINDER_TASK_UPDATE", "用药提醒", task.id(), "SUCCESS",
            Map.of("medicineName", task.medicineName(), "changes", changes));
        return new ReminderDtos.UpdateTaskResponse(itemOf(task.id()), true, changes);
    }

    /** 改计划的服药时间点（可同时改剂量） */
    @Transactional
    public ReminderDtos.UpdatePlanResult updatePlan(User user, String planId, ReminderDtos.UpdatePlanRequest req) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId);
        List<TaskRow> all = reminders.findTasksOfPlans(List.of(planId));
        if (all.isEmpty()) {
            throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划没有任何提醒", HttpStatus.NOT_FOUND);
        }
        TaskRow sample = all.get(0);
        List<String> times = normalizeTimes(req.times());
        List<String> oldTimes = timesOf(all);
        int intervalDays = sample.intervalDays() == null ? 1 : sample.intervalDays();
        LocalDate start = orToday(sample.startDate());
        int durationDays = durationOf(sample);

        List<String> changes = new ArrayList<>();
        boolean timesChanged = !new HashSet<>(oldTimes).equals(new HashSet<>(times));
        if (timesChanged) {
            changes.add("服药时间：" + String.join("、", oldTimes) + " → " + String.join("、", times));
        }
        String dosage = blankToNull(req.dosageText());
        boolean dosageChanged = dosage != null && !dosage.equals(sample.dosageText());
        if (dosageChanged) {
            reminders.updatePlanDosage(planId, dosage);
            changes.add("剂量：" + sample.dosageText() + " → " + dosage);
        }

        if (!timesChanged && !dosageChanged) {
            return new ReminderDtos.UpdatePlanResult(planId, false, List.of(), 0, 0, 0, List.of());
        }
        Reconcile reconcile = timesChanged
            ? reconcile(user, plan, times, intervalDays, durationDays, start, "调整计划")
            : new Reconcile(0, 0, 0, List.of());

        audit.record(user, "REMINDER_PLAN_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", sample.medicineName(), "changes", changes));
        return new ReminderDtos.UpdatePlanResult(planId, true, changes,
            reconcile.added(), reconcile.restored(), reconcile.cancelled(), reconcile.keptFacts());
    }

    /** 调整周期：改持续天数与服药间隔，排期随之重算 */
    @Transactional
    public ReminderDtos.UpdateCycleResult updateCycle(User user, String planId, ReminderDtos.UpdateCycleRequest req) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId);
        List<TaskRow> all = reminders.findTasksOfPlans(List.of(planId));
        if (all.isEmpty()) {
            throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划没有任何提醒", HttpStatus.NOT_FOUND);
        }
        TaskRow sample = all.get(0);
        List<String> times = timesOf(all);
        LocalDate start = orToday(sample.startDate());
        int oldInterval = sample.intervalDays() == null ? 1 : sample.intervalDays();
        int oldDuration = durationOf(sample);

        int durationDays = clamp(req.durationDays(), 1, MAX_DURATION_DAYS);
        int intervalDays = req.intervalDays() == null ? oldInterval : clamp(req.intervalDays(), 1, MAX_INTERVAL_DAYS);

        if (durationDays == oldDuration && intervalDays == oldInterval) {
            return new ReminderDtos.UpdateCycleResult(planId, false, start.toString(), durationDays,
                intervalDays, 0, 0, 0, List.of());
        }
        // 没有任何时间点的计划不该存在；真遇到也要能继续，而不是抛空指针
        List<String> safeTimes = times.isEmpty() ? List.of("08:00") : times;

        Reconcile reconcile = reconcile(user, plan, safeTimes, intervalDays, durationDays, start, "调整周期");
        audit.record(user, "REMINDER_PERIOD_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", sample.medicineName(), "durationDays", durationDays, "intervalDays", intervalDays));

        return new ReminderDtos.UpdateCycleResult(planId, true, start.toString(), durationDays, intervalDays,
            reconcile.added(), reconcile.restored(), reconcile.cancelled(), reconcile.keptFacts());
    }

    /** 排期重算的结果 */
    private record Reconcile(int added, int restored, int cancelled, List<String> keptFacts) { }

    /**
     * 按给定的时间点、间隔与周期重算排期。
     *
     * 三条原则：
     * - **缺失的时点补上**，且优先复活曾被作废的行：唯一键 uk_plan_schedule 不排除 CANCELLED，
     *   直接 INSERT 在"这个时刻曾经有过任务"时必然撞键；复活还让历史记录继续对得上。
     * - **多余的待办作废**，不物理删除——历史服药记录通过 reminder_task_id 指向它。
     * - **已处理过的（已服/漏服/跳过）原样保留**，只登记为 keptFacts。
     *   排期调整不该改写"已经发生过什么"，那是两件事。
     */
    private Reconcile reconcile(User user, ReminderRepository.PlanRef plan, List<String> times,
                                int intervalDays, int durationDays, LocalDate start, String reason) {
        LocalDate today = LocalDate.now();
        LocalDate end = start.plusDays(durationDays - 1L);

        Set<LocalDateTime> expected = new LinkedHashSet<>();
        for (int offset = 0; offset < durationDays; offset += intervalDays) {
            LocalDate date = start.plusDays(offset);
            if (date.isBefore(today)) continue;   // 过去的日子由下面的"多余待办"分支处理
            for (String time : times) expected.add(LocalDateTime.of(date, LocalTime.parse(time)));
        }

        LocalDateTime now = LocalDateTime.now();
        int cancelled = 0; int restored = 0;
        List<String> keptFacts = new ArrayList<>();

        for (TaskRow row : reminders.findTasksOfPlans(List.of(plan.id()))) {
            LocalDateTime at = parse(row.scheduledAt());
            boolean stillExpected = at != null && expected.remove(at);

            if (stillExpected) {
                /*
                 * 排期结果里仍然有这个时点：若它当前是作废状态，说明"缩短周期/改间隔时被砍掉、
                 * 现在又排回来了"——复活它，而不是在下面当成缺失时点去新建。
                 * 一开始漏了这一支：作废行被当作"该留的"直接跳过，
                 * 于是延长周期后剂次凭空消失（added=0、restored=0），列表里少了好几剂却没有任何报错。
                 */
                if ("CANCELLED".equals(row.status())) {
                    reminders.updateTaskStatus(row.id(), !at.isAfter(now) ? "SKIPPED" : "PENDING", null);
                    restored++;
                }
                continue;
            }

            // 已经是作废状态的不再重复计数：上一次调整留下的作废行仍然躺在库里，
            // 把它们算进本次的 cancelled 会让"作废了 14 次"这种数字出现在只有 10 剂的计划上
            if ("CANCELLED".equals(row.status())) continue;
            if ("COMPLETED".equals(row.status()) || "MISSED".equals(row.status()) || "SKIPPED".equals(row.status())) {
                keptFacts.add(factOf(row));
                continue;
            }
            reminders.updateTaskStatus(row.id(), "CANCELLED", null);
            cancelled++;
        }

        String actorRole = actorRole(user);
        int added = 0;
        for (LocalDateTime at : expected) {
            boolean past = !at.isAfter(now);
            ReminderRepository.UpsertResult upsert = reminders.upsertTaskReporting(plan.id(), at,
                past ? "SKIPPED" : "PENDING");
            if (upsert.revived()) restored++; else added++;
            if (past) {
                reminders.insertRecord(UUID.randomUUID().toString(), upsert.id(), "SKIPPED",
                    plan.medicineName(), user.getId(), actorRole, reason + "时该时间点已过");
            }
        }

        reminders.updatePlanSchedule(plan.id(), scheduleRule(times, intervalDays, durationDays),
            frequencyLabel(intervalDays, times.size()), start, end);
        return new Reconcile(added, restored, cancelled, keptFacts);
    }

    /** 计划当前在用的时间点：从任务反推，而不是读 schedule_rule——旧数据里那个键可能是空的 */
    private static List<String> timesOf(List<TaskRow> tasks) {
        return tasks.stream()
            .filter(row -> !"CANCELLED".equals(row.status()))
            .map(row -> timeText(row.scheduledAt()))
            .distinct().sorted().toList();
    }

    private static LocalDate orToday(String date) {
        LocalDate parsed = parseDate(date);
        return parsed == null ? LocalDate.now() : parsed;
    }

    /** 持续天数：优先取配置，取不到用起止日期反推（隔日服药时后者会把周期算短） */
    private static int durationOf(TaskRow sample) {
        if (sample.durationDays() != null && sample.durationDays() > 0) return sample.durationDays();
        LocalDate start = parseDate(sample.startDate());
        LocalDate end = parseDate(sample.endDate());
        if (start != null && end != null) return (int) (end.toEpochDay() - start.toEpochDay()) + 1;
        return LONG_TERM_WINDOW_DAYS;
    }

    /** 'YYYY-MM-DDTHH:mm:ss' → 'YYYY-MM-DD HH:mm'，与 keptFacts 的既有文案保持一致 */
    private static String factOf(TaskRow row) {
        return row.scheduledAt().replace('T', ' ').substring(0, 16);
    }

    /* --------------------------------- 服药日历 -------------------------------- */

    /** 计划配色：与前端日历图例同源，且刻意避开状态色——环与芯同色就等于丢了其中一个通道 */
    private static final String[] PLAN_COLORS = {
        "#2563eb", "#f59e0b", "#0f9d76", "#9333ea", "#dc2626", "#0891b2", "#db2777", "#65a30d"
    };

    /** 一天里有多种状态时，取"最需要注意"的那个作为格子状态 */
    private static final Map<String, Integer> STATUS_PRIORITY =
        Map.of("PENDING", 5, "POSTPONED", 4, "MISSED", 3, "COMPLETED", 2, "SKIPPED", 1);

    @Transactional(readOnly = true)
    public ReminderDtos.CalendarResponse calendar(User user, String profileId, String month,
                                                  Integer missedMinutes) {
        String target = (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user)
            : profileId;
        if (target == null) {
            return new ReminderDtos.CalendarResponse(month, List.of(), List.of(), null, emptySummary());
        }
        profiles.requirePermission(user, target, "VIEW_REMINDERS");

        ReminderDtos.CalendarRange range = rangeOf(target);

        /*
         * 月份校验以"能否解析成日期"为准，而不是以字符串形状为准。
         * "2026-13" 完全符合 ^\d{4}-\d{2}$，却不是一个真实存在的月份——
         * 只验形状的话它会一路走到 LocalDate.parse 才炸，最终表现为 500，
         * 客户端以为自己传的是合法参数，服务端却给了个"服务器错误"。
         * 不合法时返回空日历而不是悄悄换成当前月：参数写错要看得见。
         */
        LocalDate first;
        try {
            first = LocalDate.parse(String.valueOf(month) + "-01");
        } catch (Exception invalid) {
            return new ReminderDtos.CalendarResponse(month, List.of(), List.of(), range, emptySummary());
        }
        List<TaskRow> monthTasks = reminders.findTasksBetween(target, first.atStartOfDay(),
            first.plusMonths(1).atStartOfDay());
        if (monthTasks.isEmpty()) {
            return new ReminderDtos.CalendarResponse(month, List.of(), List.of(), range, emptySummary());
        }

        // 谱系要取整条链：根可能在本月之前，载体可能落在下月，只取本月会回溯不到根
        List<String> planIds = monthTasks.stream().map(TaskRow::planId).distinct().toList();
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(planIds));

        /*
         * 按谱系归并成"剂次"，一个剂次只登记一次，并归属到**根（原定时间）**所在的日期。
         *
         * 若按任务条数直接统计，一次延后会让同一剂药出现两条任务（原任务 + 新载体），
         * 于是 expected、pending、plans[].pendingCount 全部偏大，用户看到"今天要吃 4 次"，实际只有 2 剂。
         * 归属到根还有一个好处：跨零点的延后仍然算在它原本该服的那一天，这符合服药依从性的口径。
         */
        Map<String, List<TaskRow>> doses = new LinkedHashMap<>();
        for (TaskRow row : monthTasks) {
            List<TaskRow> chain = lineage.chain(row);
            doses.putIfAbsent(chain.get(0).id(), chain);
        }

        int windowMinutes = missedWindowMinutes(target);
        LocalDateTime now = LocalDateTime.now();

        Map<String, List<Dose>> byDate = new TreeMap<>();
        for (List<TaskRow> chain : doses.values()) {
            TaskRow root = chain.get(0);
            // 历史日期上过了判定窗口还没确认的剂次，按漏服统计（见 calendarStatus）
            String status = calendarStatus(doseStatus(chain), root.scheduledAt(), now, windowMinutes);
            /*
             * 整条链都被作废的剂次不进日历。
             * 最典型的来源是"删除计划"：那时该计划下所有待服剂次都被置为 CANCELLED，
             * 它们已经不属于任何在进行的排期，留在日历里只会让"应服次数"虚高。
             */
            if (status == null) continue;
            LocalDate date = parse(root.scheduledAt()).toLocalDate();
            byDate.computeIfAbsent(date.toString(), key -> new ArrayList<>()).add(new Dose(root, status));
        }

        List<String> colorOrder = reminders.findPlanFirstDates(target).stream()
            .map(ReminderRepository.PlanFirstDate::planId).toList();
        boolean own = profiles.isOwnProfile(user, target);
        boolean authorized = own || reminders.hasAddOtcAuthorization(target, user.getId());

        List<ReminderDtos.CalendarDay> days = new ArrayList<>();
        Map<String, int[]> planTally = new LinkedHashMap<>();
        int expected = 0; int taken = 0; int missed = 0; int skipped = 0; int pending = 0;

        for (Map.Entry<String, List<Dose>> entry : byDate.entrySet()) {
            List<Dose> dayDoses = entry.getValue();
            int dayTaken = (int) dayDoses.stream().filter(d -> "COMPLETED".equals(d.status)).count();
            int dayMissed = (int) dayDoses.stream().filter(d -> "MISSED".equals(d.status)).count();
            int daySkipped = (int) dayDoses.stream().filter(d -> "SKIPPED".equals(d.status)).count();
            // 延后中的剂次仍算"待服"：它还没被处理，只是时间挪了
            int dayPending = (int) dayDoses.stream()
                .filter(d -> "PENDING".equals(d.status) || "POSTPONED".equals(d.status)).count();

            expected += dayDoses.size() - daySkipped;
            taken += dayTaken; missed += dayMissed; skipped += daySkipped; pending += dayPending;

            List<ReminderDtos.CalendarItem> items = new ArrayList<>();
            Map<String, List<Dose>> byPlan = new LinkedHashMap<>();
            for (Dose dose : dayDoses) {
                TaskRow root = dose.root;
                items.add(new ReminderDtos.CalendarItem(root.id(), root.planId(), root.scheduledAt(),
                    root.medicineName(), root.dosageText(), dose.status));
                byPlan.computeIfAbsent(root.planId(), key -> new ArrayList<>()).add(dose);
            }

            List<ReminderDtos.CalendarPlanMark> marks = new ArrayList<>();
            for (Map.Entry<String, List<Dose>> planEntry : byPlan.entrySet()) {
                List<Dose> list = planEntry.getValue();
                int planTaken = (int) list.stream().filter(d -> "COMPLETED".equals(d.status)).count();
                marks.add(new ReminderDtos.CalendarPlanMark(planEntry.getKey(),
                    colorOf(colorOrder, planEntry.getKey()), highest(list.stream().map(d -> d.status).toList()),
                    list.size(), planTaken));

                // 计划卡片上的"待服次数"：整个月累计，不只算某一天
                int[] tally = planTally.computeIfAbsent(planEntry.getKey(), key -> new int[1]);
                tally[0] += (int) list.stream()
                    .filter(d -> "PENDING".equals(d.status) || "POSTPONED".equals(d.status)).count();
            }

            LocalDate date = LocalDate.parse(entry.getKey());
            days.add(new ReminderDtos.CalendarDay(entry.getKey(), date.getDayOfMonth(),
                dayDoses.size() - daySkipped, dayTaken, dayMissed, daySkipped, dayPending,
                // 格子取色优先级：还有待服 > 有漏服 > 已服用 > 仅跳过
                dayPending > 0 ? "PENDING" : dayMissed > 0 ? "MISSED" : dayTaken > 0 ? "COMPLETED" : "SKIPPED",
                marks, items));
        }

        List<ReminderDtos.CalendarPlan> plans = new ArrayList<>();
        for (String planId : planIds) {
            TaskRow sample = monthTasks.stream().filter(r -> r.planId().equals(planId)).findFirst().orElse(null);
            if (sample == null) continue;

            List<String> times = reminders.findTasksOfPlans(List.of(planId)).stream()
                .filter(r -> !"CANCELLED".equals(r.status()))
                .map(r -> timeText(r.scheduledAt()))
                .distinct().sorted().toList();

            int[] tally = planTally.getOrDefault(planId, new int[1]);
            String block = blockReason(sample, authorized);

            plans.add(new ReminderDtos.CalendarPlan(planId, sample.medicineName(), sourceLabel(sample),
                colorOf(colorOrder, planId), sample.frequencyText(),
                sample.intervalDays() == null ? 1 : sample.intervalDays(),
                sample.startDate(), planDurationDays(sample), times, sample.dosageText(), sample.medicineId(),
                tally[0], sample.deletedAt() != null, block == null, sample.planPausedAt() != null, block));
        }
        plans.sort(Comparator.comparing(ReminderDtos.CalendarPlan::startDate,
            Comparator.nullsLast(Comparator.naturalOrder())));

        // rate 只在有应服次数时给出；expected 为 0 时返回 null，因为"0%"和"没有应服"是两回事
        Double rate = expected == 0 ? null : Math.round(taken * 1000.0 / expected) / 10.0;
        return new ReminderDtos.CalendarResponse(month, days, plans, range,
            new ReminderDtos.CalendarSummary(expected, taken, missed, skipped, pending, days.size(), rate));
    }

    /** 一个剂次：谱系根 + 归并后的状态 */
    private record Dose(TaskRow root, String status) { }

    /** 一剂的状态取谱系里的最终结论；整条链都作废时返回 null（调用方跳过该剂次） */
    private static String doseStatus(List<TaskRow> chain) {
        List<String> statuses = chain.stream()
            .filter(node -> !"CANCELLED".equals(node.status()))
            .map(TaskRow::status).toList();
        return statuses.isEmpty() ? null : doseOutcome(statuses);
    }

    /**
     * 谱系里延后根会一直是 POSTPONED，真正吃过的是后面那条 COMPLETED 载体。
     * 一剂药的最终结论以终态为准；日历格子的"最需要注意"配色仍走 highest()，
     * 两者用途不同：这里回答"这一剂到底怎么样了"，那里回答"今天还要不要管"。
     */
    static String doseOutcome(List<String> statuses) {
        for (String terminal : List.of("COMPLETED", "SKIPPED", "MISSED")) {
            if (statuses.contains(terminal)) return terminal;
        }
        return statuses.contains("PENDING") ? "PENDING" : "POSTPONED";
    }

    /**
     * 日历上对「已经过去的日期」补一次漏服判定。
     *
     * 漏服不是只有用户点一下才成立：过了判定窗口仍无结论，这一剂事实上已经错过了。
     * 库里它仍是 PENDING——当天打开页面还能补记，到期扫描也据此决定要不要写记录——
     * 但日历是回头看依从性的地方，把几天前的剂次继续算作「待服药」会让漏服统计少算。
     *
     * 只翻过去日期：今天的剂次还在待办里，用户本日内仍可补记；
     * 是否落成不可覆盖的记录由「超时自动记录漏服」开关决定，读取接口不写数据。
     */
    static String calendarStatus(String status, String rootScheduledAt, LocalDateTime now, int windowMinutes) {
        if (!"PENDING".equals(status) && !"POSTPONED".equals(status)) return status;
        LocalDateTime scheduled = parse(rootScheduledAt);
        if (scheduled == null) return status;
        if (!scheduled.toLocalDate().isBefore(now.toLocalDate())) return status;
        return now.isAfter(scheduled.plusMinutes(windowMinutes)) ? "MISSED" : status;
    }

    /**
     * 「确认服药」窗口的纯函数判定：本日、且时间点不晚于 now + aheadMinutes（含等号）。
     * 只约束 TAKEN / PARTIAL；本日已过的时间点仍可补记，解析失败按不可确认处理。
     */
    static boolean confirmAllowed(String scheduledAt, LocalDateTime now, int aheadMinutes) {
        LocalDateTime scheduled = parse(scheduledAt);
        if (scheduled == null || now == null) return false;
        if (!scheduled.toLocalDate().equals(now.toLocalDate())) return false;
        return !scheduled.isAfter(now.plusMinutes(aheadMinutes));
    }

    private static String highest(List<String> statuses) {
        String best = null;
        int bestRank = 0;
        for (String status : statuses) {
            int rank = STATUS_PRIORITY.getOrDefault(status, 0);
            if (rank > bestRank) { bestRank = rank; best = status; }
        }
        return best == null ? "SKIPPED" : best;
    }

    /** 颜色按"该档案最早服药日"排序取，跨月稳定；本月的计划顺序变了也不会换色 */
    private static String colorOf(List<String> colorOrder, String planId) {
        int index = colorOrder.indexOf(planId);
        return PLAN_COLORS[Math.max(0, index) % PLAN_COLORS.length];
    }

    /** 计划能否编辑；返回 null 表示可编辑，否则是"为什么不行"的原因 */
    private String blockReason(TaskRow sample, boolean authorized) {
        if (sample.deletedAt() != null) return "该用药计划已删除，不能再修改";
        if (!"SELF_OTC".equals(sample.sourceType()) && !"GUARDIAN_OTC".equals(sample.sourceType())) {
            return "来自医嘱的提醒不能直接修改，请由医生改版医嘱";
        }
        return authorized ? null : "未获得该档案的「添加 OTC 提醒」授权";
    }

    private ReminderDtos.CalendarRange rangeOf(String profileId) {
        String[] months = reminders.findMonthRange(profileId);
        return months == null ? null : new ReminderDtos.CalendarRange(months[0], months[1]);
    }

    private static ReminderDtos.CalendarSummary emptySummary() {
        return new ReminderDtos.CalendarSummary(0, 0, 0, 0, 0, 0, null);
    }

    /* ------------------------------- 字段装配 ------------------------------- */

    private ReminderDtos.ReminderItem toItem(TaskRow row, Lineage lineage) {
        List<TaskRow> chain = lineage.chain(row);
        TaskRow root = chain.get(0);

        // 已延后次数 = 谱系里除根之外、且未作废的节点数。作废的延后不占次数，
        // 否则用户取消一次延后就会发现"次数没还回来"。
        int postponeCount = (int) chain.stream()
            .filter(node -> !node.id().equals(root.id()))
            .filter(node -> !"CANCELLED".equals(node.status()))
            .count();

        CancelInfo cancel = cancelInfo(root, chain);

        return new ReminderDtos.ReminderItem(
            row.id(), row.planId(), row.profileId(), row.medicineId(), row.medicineName(),
            row.dosageText(), row.frequencyText(), row.sourceType(), sourceLabel(row),
            row.scheduledAt(), row.status(), row.postponedUntil(), row.sourceTaskId(),
            row.startDate(), row.durationDays(), row.intervalDays(),
            row.profileName(),
            postponeCount, Math.max(0, MAX_POSTPONE_TIMES - postponeCount),
            root.scheduledAt(), cancel.targetAt(), cancel.allowed(), cancel.reason(),
            row.startDate(), planDurationDays(row), row.intervalDays() == null ? 1 : row.intervalDays(),
            row.deletedAt(), row.planPausedAt());
    }

    /**
     * 来源文案。
     *
     * 库里没有这一列，是读的时候拼出来的——它是对外展示的事实描述，
     * 与 source_type 一一对应，不做成列可以减少"类型改了文案没改"的不一致。
     *
     * 已知偏差：医嘱来源在 mock 里显示为「医生医嘱 rx-1」（处方 id），
     * 这里拿到的是 prescription_version_id。演示数据里没有医嘱来源的计划，
     * 待医嘱模块落地后一并统一。
     */
    private static String sourceLabel(TaskRow row) {
        return switch (row.sourceType() == null ? "" : row.sourceType()) {
            case "SELF_OTC" -> "本人添加的 OTC 提醒";
            case "GUARDIAN_OTC" -> "亲友／照护人" + or(row.creatorName(), "其他成员") + "代录的 OTC 提醒";
            case "DOCTOR_PRESCRIPTION" -> "医生医嘱 " + or(row.prescriptionVersionId(), "-");
            case "SPECIAL_PROOF" -> "证明申请 " + or(row.specialRequestId(), "-") + " 复核通过";
            default -> or(row.sourceType(), "未知来源");
        };
    }

    /**
     * 计划持续天数：优先取任务自带的配置，取不到再用起止日期反推。
     *
     * 隔日服药时最后一天不是周期的最后一天，用日期反推会把周期算短，
     * 所以有配置就必须用配置——这正是 schedule_rule 里那个 durationDays 存在的意义。
     */
    private static Integer planDurationDays(TaskRow row) {
        if (row.durationDays() != null) return row.durationDays();
        if (row.startDate() == null || row.endDate() == null) return null;
        try {
            LocalDate start = LocalDate.parse(row.startDate());
            LocalDate end = LocalDate.parse(row.endDate());
            return (int) (end.toEpochDay() - start.toEpochDay()) + 1;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 取消延后的判定结果 */
    private record CancelInfo(boolean allowed, String targetAt, String reason) { }

    /**
     * 能否取消延后。
     *
     * 三个条件缺一不可，且理由要说清楚"现在为什么不行"——这个按钮点不动时，
     * 用户需要知道是"已经到点了"还是"本来就没延后过"，一句"不允许"等于把人堵死。
     */
    private CancelInfo cancelInfo(TaskRow root, List<TaskRow> chain) {
        // 没有非作废的后继，说明这一剂根本没延后过
        boolean everPostponed = chain.stream()
            .anyMatch(node -> !node.id().equals(root.id()) && !"CANCELLED".equals(node.status()));
        if (!everPostponed) return new CancelInfo(false, null, null);

        if (!"POSTPONED".equals(root.status())) {
            return new CancelInfo(false, null, "这一剂的原始任务不是延后状态，无法恢复");
        }

        Optional<TaskRow> pending = chain.stream()
            .filter(node -> "PENDING".equals(node.status()))
            .max(Comparator.comparing(TaskRow::scheduledAt));
        if (pending.isEmpty()) return new CancelInfo(false, null, null);

        TaskRow carrier = pending.get();
        LocalDateTime targetAt = parse(carrier.scheduledAt());
        LocalDateTime now = LocalDateTime.now();
        if (targetAt != null && !now.isBefore(targetAt)) {
            return new CancelInfo(false, carrier.scheduledAt(),
                "已到延后时间（" + targetAt.format(HM) + "），不能再取消延后，请重新安排时间。");
        }

        // 复核漏服窗口：窗口起点是谱系根的**原定**时间，不随延后重置
        LocalDateTime origin = parse(root.scheduledAt());
        if (origin != null) {
            LocalDateTime deadline = origin.plusMinutes(missedWindowMinutes(root.profileId()));
            if (now.isAfter(deadline)) {
                return new CancelInfo(false, carrier.scheduledAt(),
                    "已超过漏服判定窗口（" + deadline.format(HM) + "），取消延后会变成一剂过期欠账。");
            }
        }
        return new CancelInfo(true, carrier.scheduledAt(), null);
    }

    /* ------------------------------- 延后谱系 ------------------------------- */

    /**
     * 一剂药的延后谱系。
     *
     * 延后不是改时间，而是把原任务置为 POSTPONED、另生成一条新任务指向它（source_task_id）。
     * 因此"这一剂延后过几次""原定几点"这类问题，都必须沿这条链回溯，
     * 而不是只看当前这条任务——只看当前任务的话，页面第一次刷新就数不出正确的剩余次数。
     */
    private static final class Lineage {
        private final Map<String, TaskRow> byId = new HashMap<>();
        private final Map<String, List<TaskRow>> children = new HashMap<>();

        static Lineage of(List<TaskRow> tasks) {
            Lineage lineage = new Lineage();
            tasks.forEach(task -> lineage.byId.put(task.id(), task));
            tasks.forEach(task -> {
                if (task.sourceTaskId() != null) {
                    lineage.children.computeIfAbsent(task.sourceTaskId(), k -> new ArrayList<>()).add(task);
                }
            });
            return lineage;
        }

        /** 沿 source_task_id 回溯到根；带已访问集合，脏数据成环时不会死循环 */
        private String rootIdOf(TaskRow task) {
            String id = task.id();
            Set<String> seen = new HashSet<>();
            while (seen.add(id)) {
                TaskRow current = byId.get(id);
                if (current == null || current.sourceTaskId() == null) return id;
                id = current.sourceTaskId();
            }
            return id;
        }

        /** 根 + 全部后继。**根恒在首位**，其余按时间升序 */
        List<TaskRow> chain(TaskRow task) {
            String rootId = rootIdOf(task);
            List<TaskRow> collected = new ArrayList<>();
            Deque<String> queue = new ArrayDeque<>();
            Set<String> seen = new HashSet<>();
            queue.add(rootId);
            while (!queue.isEmpty()) {
                String id = queue.poll();
                if (!seen.add(id)) continue;
                TaskRow node = byId.get(id);
                if (node == null) continue;
                collected.add(node);
                children.getOrDefault(id, List.of()).forEach(child -> queue.add(child.id()));
            }
            /*
             * 根由拓扑决定，不由时间决定。
             *
             * 曾经这里是"按 scheduled_at 升序，取第一条当根"——那是错的：
             * 把一个远在未来的剂次延后到"现在 +30 分钟"，新载体的时间会比原定时间更早，
             * 排序后它反而排到前面被当成根，于是"原始任务是不是延后状态""已延后几次"
             * 这些判断全部基于错误的节点，表现为第二次延后和取消延后莫名失败。
             * 谱系的方向只由 source_task_id 决定，时间顺序与它无关。
             */
            collected.sort(Comparator.comparing((TaskRow row) -> !row.id().equals(rootId))
                .thenComparing(TaskRow::scheduledAt));
            return collected;
        }
    }

    /* --------------------------------- 工具 --------------------------------- */

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static LocalDateTime parse(String iso) {
        try {
            return iso == null ? null : LocalDateTime.parse(iso);
        } catch (Exception ignored) {
            return null;
        }
    }
}
