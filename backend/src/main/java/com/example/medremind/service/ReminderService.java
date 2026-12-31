package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.ReminderDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.ReminderRepository.TaskRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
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

    private static final Logger log = LoggerFactory.getLogger(ReminderService.class);

    /** 一剂药最多可延后 2 次。上限属于用药安全策略，不放在客户端也不入库做成可配置 */
    private static final int MAX_POSTPONE_TIMES = ReminderPreferenceService.MAX_SNOOZE;

    /** 单次延后上限 12 小时。再长就不是"延后"而是改计划了，应当去改服药时间 */
    private static final int MAX_POSTPONE_MINUTES = 720;

    /** 漏服窗口的取值边界，与前端偏好设置的 5~1440 分钟保持一致 */
    private static final int MIN_MISSED_WINDOW_MINUTES = 5;
    private static final int MAX_MISSED_WINDOW_MINUTES = 1440;

    /**
     * 漏服判定窗口的服务端兜底值：档案 id 缺失或偏好服务取不到值时才用。
     * 正常路径一律读档案有效负责人的设置（见 ReminderPreferenceService）。
     */
    private static final int DEFAULT_MISSED_WINDOW_MINUTES = 120;

    /** 「确认服药」窗口：仅本日、且卡片时间点不晚于服务器当前时间 + 120 分钟的剂次可确认。
     *  服务端安全策略，固定 2 小时、以后端为准，不进 application.yml、不注入 Clock。 */
    private static final int CONFIRM_AHEAD_MINUTES = 120;

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final ReminderRepository reminders;
    private final MedicationProfileService profiles;
    private final AuditService audit;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final ReminderPreferenceService prefs;
    private final JdbcTemplate jdbc;
    private final ReminderAlertService alerts;
    private final PlanInventoryService stock;
    private final PlanConflictService planConflicts;

    public ReminderService(ReminderRepository reminders, MedicationProfileService profiles, AuditService audit,
                           com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                           ReminderPreferenceService prefs, JdbcTemplate jdbc, ReminderAlertService alerts,
                           PlanInventoryService stock, PlanConflictService planConflicts) {
        this.planConflicts = planConflicts;
        this.stock = stock;
        this.reminders = reminders;
        this.profiles = profiles;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.prefs = prefs;
        this.jdbc = jdbc;
        this.alerts = alerts;
    }

    /** 只汇总有查看权的档案。沿用单档案的任务谱系、确认授权和提醒窗口。 */
    @Transactional(readOnly = true)
    public List<ReminderDtos.ReminderItem> family(User user, String profileId, String from, String through) {
        List<String> visible;
        if (blankToNull(profileId) != null) {
            profiles.requirePermission(user, profileId, "VIEW_REMINDERS");
            visible = List.of(profileId);
        } else {
            visible = profiles.reminderProfileIds(user);
        }
        LocalDateTime until = through == null ? null : fromDate(through).plusDays(1);
        var rows = reminders.findTasks(visible, null, fromDate(from), until);
        return reminderItems(user, rows, true);
    }

    /**
     * 提醒列表。
     *
     * 默认只看今天及以后，且不含 CANCELLED：CANCELLED 是"这一剂已经不需要服了"的作废记录，
     * 它必须留在库里（历史服药记录要靠它对齐），但不该出现在待办视图里。
     *
     * from 可选（YYYY-MM-DD）：传入时按该下界返回历史剂次（近 7 天 / 本月 / 全部等范围由前端换算），
     * 用于「服药清单」的时间范围筛选；缺省保持今日待办口径。
     *
     * profileId 缺省时取当前档案；无论哪一种，都先过一遍可访问判定——
     * 否则这个接口会成为"换个 id 就能读别人档案"的口子。
     */
    @Transactional(readOnly = true)
    public List<ReminderDtos.ReminderItem> list(User user, String profileId, String status, String from) {
        String target = (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user)
            : profileId;
        if (target == null && (profileId == null || profileId.isBlank())) {
            var managed = profiles.list(user).stream().filter(p -> "DEPENDENT".equals(p.profileType())
                && p.ownerUserId() == null && user.getId().equals(p.primaryContactUserId())).toList();
            if (managed.size() == 1) target = managed.get(0).id();
        }
        if (target == null) return List.of();
        profiles.requirePermission(user, target, "VIEW_REMINDERS");

        return reminderItems(user, reminders.findTasks(target, blankToNull(status), fromDate(from)), false);
    }

    private List<ReminderDtos.ReminderItem> reminderItems(User user, List<TaskRow> rows, boolean family) {
        if (rows.isEmpty()) return List.of();
        // 跨日延后要看完整谱系，不能把区间外的新任务和区间内的原任务各算一剂。
        Lineage lineage = Lineage.of(reminders.findTasksOfPlans(rows.stream().map(TaskRow::planId).distinct().toList()));
        Map<String, Boolean> recordable = new HashMap<>();
        Map<String, Integer> warnings = new HashMap<>();
        Map<String, ReminderDtos.ReminderItem> items = new LinkedHashMap<>();
        for (TaskRow row : rows) {
            if (items.containsKey(row.id())) continue;
            if (family && "POSTPONED".equals(row.status()) && lineage.children.getOrDefault(row.id(), List.of())
                .stream().anyMatch(child -> !"CANCELLED".equals(child.status()))) continue;
            boolean allowed = recordable.computeIfAbsent(row.profileId(),
                id -> profiles.hasPermission(user, id, "CONFIRM_MEDICATION"));
            int warning = warnings.computeIfAbsent(row.profileId(), prefs::warningMinutesForProfile);
            items.put(row.id(), toItem(row, lineage, allowed, warning, false));
        }
        return List.copyOf(items.values());
    }

    /**
     * 按任务 id 读取单条提醒，含历史剂次。
     *
     * 消息中心的 /reminders/{taskId} 最终落在这里：漏服任务是"过去的剂次"，
     * 根本不会出现在 list() 的今日待办里，详情页不能再靠列表去 find。
     * 不按日期/状态过滤，但权限按任务所属档案校验，且不存在与无权统一 404。
     */
    @Transactional(readOnly = true)
    public ReminderDtos.ReminderItem detail(User user, String id) {
        TaskRow row = reminders.findTaskById(id);
        if (row == null) throw notFound();
        profiles.requirePermission(user, row.profileId(), "VIEW_REMINDERS");
        // 复用列表接口的装配，字段口径完全一致；CANCELLED / 已删除计划的历史任务也照常返回
        boolean canRecord=profiles.hasPermission(user,row.profileId(),"CONFIRM_MEDICATION");
        boolean canCorrect=canRecord && "COMPLETED".equals(row.status()) && jdbc.queryForList("""
            SELECT actor_id FROM medication_records
             WHERE reminder_task_id=? AND action IN ('TAKEN','PARTIAL') AND voided_at IS NULL
             ORDER BY actual_at DESC,id DESC LIMIT 1
            """,String.class,id).contains(user.getId());
        return toItem(row, Lineage.of(reminders.findTasksOfPlans(List.of(row.planId()))),
            canRecord,prefs.warningMinutesForProfile(row.profileId()),canCorrect);
    }

    /* ------------------------------- 创建 OTC ------------------------------- */

    /** 长期提醒（durationDays 为 0）只生成一个 7 天窗口，而不是一次写下成千上万条任务 */
    private static final int LONG_TERM_WINDOW_DAYS = 7;
    /** 剩余可用窗口不足 3 天就再补一个 7 天窗口，保证用户始终有未来剂次可看 */
    private static final int ROLLING_THRESHOLD_DAYS = 3;
    private static final int MAX_INTERVAL_DAYS = 30;
    private static final int MAX_DURATION_DAYS = 365;

    @Transactional
    public ReminderDtos.CreateOtcResponse createOtc(User user, ReminderDtos.CreateOtcRequest req) {
        // 档案必须先过可访问判定，否则这个接口就成了"给别人的档案塞提醒"的口子
        jdbc.queryForList("SELECT id FROM medication_profiles WHERE id=? FOR UPDATE", req.profileId());
        profiles.requirePermission(user, req.profileId(), "ADD_OTC_REMINDER");
        if (!profiles.isOwnProfile(user, req.profileId())) {
            throw new BusinessException("PLAN_CONFIRM_REQUIRED", "请通过发送用药计划由家人确认开启提醒", HttpStatus.FORBIDDEN);
        }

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
                "该药品属于特殊管理药品：不能通过普通用药入口创建提醒，需要有效医嘱并通过证明复核", HttpStatus.FORBIDDEN);
        }

        // 处方药与非处方药都允许录入；特殊/管控药品已在上方拦截
        if (!Set.of("OTC", "PRESCRIPTION").contains(medicine.categoryType())) {
            throw new BusinessException("MEDICINE_CATEGORY_UNSUPPORTED", "该药品分类不支持直接创建提醒，请先联系管理员维护药品资料", HttpStatus.FORBIDDEN);
        }

        boolean own = profiles.isPersonalProfile(user, req.profileId());
        List<String> times = normalizeTimes(req.times());
        int intervalDays = clamp(req.intervalDays() == null ? 1 : req.intervalDays(), 1, MAX_INTERVAL_DAYS);
        int durationDays = Math.max(0, Math.min(req.durationDays() == null ? 0 : req.durationDays(), MAX_DURATION_DAYS));
        int spanDays = durationDays > 0 ? durationDays : LONG_TERM_WINDOW_DAYS;

        LocalDate today = LocalDate.now();
        LocalDate start = parseDate(req.startDate());
        // 开始日期不能早于今天：往过去补提醒没有意义
        if (start == null || start.isBefore(today)) start = today;
        LocalDate end = start.plusDays(spanDays - 1L);

        planConflicts.requireNoOverlap(req.profileId(), medicine.id(), medicine.displayName(),
            start, spanDays, intervalDays, times, null);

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
        java.math.BigDecimal doseAmount = validQuantity(req.doseAmount(), "单次剂量").orElse(null);
        String doseUnit = blankToNull(req.doseUnit());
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

        alerts.scanStockPlan(planId, LocalDate.now());
        audit.record(user, "REMINDER_CREATE_OTC", "用药提醒", planId, "SUCCESS",
            Map.of("profileId", req.profileId(), "medicineName", medicine.displayName(),
                "frequency", frequency, "startDate", start.toString(), "durationDays", durationDays));

        return new ReminderDtos.CreateOtcResponse(planId, itemsOf(planId, touched));
    }

    /* ---------------------------- 长期计划滚动补生成 ---------------------------- */

    /** Quartz 入口：按真实当前时间滚动；测试用带参重载注入固定时间 */
    @Transactional
    public int rollingExtend() {
        return rollingExtend(LocalDateTime.now());
    }

    /**
     * 为"无结束日期/无固定疗程"的启用计划滚动补生成任务。
     *
     * 长期计划在 createOtc 里只生成 7 天窗口（schedule_rule.durationDays=0），
     * 到点跑一次补一个窗口。窗口末端距今天不足 3 天才补；已过期时刻跳过；
     * 写入复用 upsertTask，靠 uk_plan_schedule(plan_id, scheduled_at) 与"先查后写"
     * 双重保证重复触发不产生重复任务。成功补完会把 end_date 推到新窗口末端，
     * 让计划继续保持 ACTIVE 口径。单条计划失败不阻断其它计划。
     */
    @Transactional
    public int rollingExtend(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        List<Map<String, Object>> plans = jdbc.queryForList("""
            SELECT p.id, p.end_date, p.schedule_rule
              FROM medication_plans p
             WHERE p.status = 'ACTIVE' AND p.deleted_at IS NULL AND p.reminder_enabled = 1 AND p.paused_at IS NULL AND p.care_pending=0
            """);
        int extended = 0;
        for (Map<String, Object> row : plans) {
            String planId = row.get("id") == null ? "" : row.get("id").toString();
            String rule = row.get("schedule_rule") == null ? "" : row.get("schedule_rule").toString();
            if (!isLongTerm(row.get("end_date"), rule)) continue;
            var locked = reminders.lockPublication(planId);
            if (locked == null || !locked.active() || locked.paused() || !locked.enabled()) continue;
            List<String> times = timesFromRule(planId);
            if (times.isEmpty()) continue;
            int interval = ruleInt(rule, "intervalDays", 1);
            try {
                List<TaskRow> tasks = reminders.findTasksOfPlans(List.of(planId));
                // 末端以"今天及以后的待服任务"为准；已经全部过期时从今天重新开一个窗口
                LocalDateTime lastFuture = tasks.stream()
                    .map(t -> parse(t.scheduledAt()))
                    .filter(at -> at != null && !at.toLocalDate().isBefore(today))
                    .max(Comparator.naturalOrder())
                    .orElse(null);
                LocalDate nextStart = today;
                if (lastFuture != null) {
                    if (ChronoUnit.DAYS.between(today, lastFuture.toLocalDate()) >= ROLLING_THRESHOLD_DAYS) {
                        continue;
                    }
                    nextStart = lastFuture.toLocalDate().plusDays(1);
                    if (nextStart.isBefore(today)) nextStart = today;
                }
                LocalDate nextEnd = nextStart.plusDays(LONG_TERM_WINDOW_DAYS - 1L);
                int added = 0;
                for (int offset = 0; offset < LONG_TERM_WINDOW_DAYS; offset += interval) {
                    LocalDate date = nextStart.plusDays(offset);
                    for (String time : times) {
                        LocalDateTime at = LocalDateTime.of(date, LocalTime.parse(time));
                        if (!at.isAfter(now)) continue;   // 已过期时刻不补
                        reminders.upsertTask(planId, at, "PENDING");
                        added++;
                    }
                }
                if (added == 0) continue;
                jdbc.update("UPDATE medication_plans SET end_date = ? WHERE id = ?",
                    java.sql.Date.valueOf(nextEnd), planId);
                alerts.scanStockPlan(planId, LocalDate.now());
                extended++;
            } catch (Exception e) {
                log.warn("长期计划滚动补生成失败，计划={}，错误类型={}", planId, e.getClass().getSimpleName());
            }
        }
        return extended;
    }

    /** 无 end_date 或 schedule_rule 里 durationDays<=0（长期提醒）才算可滚动 */
    private boolean isLongTerm(Object endDate, String rule) {
        if (endDate == null || endDate.toString().isBlank()) return true;
        if (rule == null || rule.isBlank() || "null".equals(rule)) return false;
        try {
            Map<?, ?> parsed = objectMapper.readValue(rule, Map.class);
            Object duration = parsed.get("durationDays");
            return duration instanceof Number number && number.intValue() <= 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    /* ------------------------------- 服药动作 ------------------------------- */

    @Transactional
    public ReminderDtos.ActionResult act(User user, String taskId, ReminderDtos.ActionRequest req) {
        TaskRow task = lockTask(user, taskId);

        // 已确认过的剂次不能被第二次覆盖：记录是追加式事实，改掉它等于篡改已发生的事
        if ("COMPLETED".equals(task.status())) {
            throw new BusinessException("ALREADY_RECORDED", "该提醒已记录过服药，不能重复记录", HttpStatus.CONFLICT);
        }
        if ("CANCELLED".equals(task.status()) || "POSTPONED".equals(task.status())) {
            throw new BusinessException("TASK_CANCELLED", "该提醒已被取消，无法记录", HttpStatus.CONFLICT);
        }

        String action = req.action() == null ? "" : req.action().trim().toUpperCase();
        // 历史或手动漏服记录可补记，保留原记录。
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
                // 否则昨天被自动标记的剂次永远补不了。补记后原系统标记作废，保留审计历史。
                LocalDateTime scheduledAt = parse(task.scheduledAt());
                boolean makingUpMissed = "MISSED".equals(task.status())
                    || scheduledAt != null && scheduledAt.isBefore(LocalDateTime.now());
                if (!makingUpMissed
                        && !confirmAllowed(task.scheduledAt(), LocalDateTime.now(), CONFIRM_AHEAD_MINUTES)) {
                    throw new BusinessException("CONFIRM_OUT_OF_WINDOW",
                        "该提醒暂不可确认：只能确认今天、且时间点在未来 2 小时内或已过的用药提醒",
                        HttpStatus.CONFLICT);
                }
                // PARTIAL 与 TAKEN 在任务状态上都记为已服用，差别只在记录里的 action——
                // "吃了一半"这件事需要留下，但不需要让任务状态变成第三种。
                int confirmed = jdbc.update("""
                    UPDATE reminder_tasks SET status='COMPLETED', postponed_until=NULL
                     WHERE id=? AND status IN ('PENDING','MISSED')
                    """, task.id());
                if (confirmed != 1) throw new BusinessException("ALREADY_RECORDED", "提醒状态已变化，请刷新",
                    HttpStatus.CONFLICT);
                String recordId = UUID.randomUUID().toString();
                reminders.insertRecord(recordId, task.id(), action, task.medicineName(), user.getId(),
                    actorRole, blankToNull(req.note()));
                if ("MISSED".equals(task.status())) {
                    jdbc.update("UPDATE medication_records SET voided_at=CURRENT_TIMESTAMP WHERE reminder_task_id=? AND action='MISSED' AND actor_role='SYSTEM' AND voided_at IS NULL", task.id());
                }
                applyIntake(task.planId(), recordId, null, req.actualQuantity(), req.actualUnit(), "TAKEN".equals(action));
                resolveUnrecordedNotice(task.id(), "已补录服用：" + task.medicineName());
                alerts.refreshStreak(task.profileId(), task.planId());
                yield new ReminderDtos.ActionResult(itemOf(task.id()), recordOf(recordId), null);
            }
            case "MISSED" -> {
                reminders.updateTaskStatus(task.id(), "MISSED", null);
                alerts.recordMissedDose(task.profileId(), task.planId(), task.id(), task.medicineName(), LocalDateTime.now());
                alerts.scanStockPlan(task.planId(), LocalDate.now());
                resolveUnrecordedNotice(task.id(), "已记录漏服：" + task.medicineName());
                yield result(task.id(), "MISSED", req.note(), task, user, actorRole, null);
            }
            case "SKIPPED" -> {
                reminders.updateTaskStatus(task.id(), "SKIPPED", null);
                alerts.refreshStreak(task.profileId(), task.planId());
                alerts.scanStockPlan(task.planId(), LocalDate.now());
                resolveUnrecordedNotice(task.id(), "已标记跳过：" + task.medicineName());
                yield result(task.id(), "SKIPPED", req.note(), task, user, actorRole, null);
            }
            case "POSTPONED" -> postpone(user, req, task, chain, root, actorRole);
            default -> throw new BusinessException("UNSUPPORTED_ACTION", "不支持的服药操作", HttpStatus.BAD_REQUEST);
        };
    }

    private TaskRow lockTask(User user, String taskId) {
        TaskRow task = reminders.findTaskById(taskId);
        if (task == null) throw notFound();
        profiles.requirePermission(user, task.profileId(), "CONFIRM_MEDICATION");
        var current = jdbc.queryForList("SELECT status FROM reminder_tasks WHERE id=? FOR UPDATE", String.class, taskId);
        if (current.isEmpty() || !current.get(0).equals(task.status())) {
            throw new BusinessException("TASK_STATUS_CHANGED", "提醒状态已变化，请刷新", HttpStatus.CONFLICT);
        }
        TaskRow locked = reminders.findTaskById(taskId);
        if (locked == null || !task.planId().equals(locked.planId())
                || !task.profileId().equals(locked.profileId())) throw notFound();
        profiles.requirePermission(user, locked.profileId(), "CONFIRM_MEDICATION");
        return locked;
    }

    private void applyIntake(String planId, String recordId, BigDecimal previous, BigDecimal entered,
                             String enteredUnit, boolean useConfirmedPlanDose) {
        var balance = stock.lock(planId);
        String unit = blankToNull(enteredUnit);
        if ((entered == null) != (unit == null) || entered != null && (entered.scale() > 2 || entered.signum() <= 0
            || entered.compareTo(BigDecimal.valueOf(100000)) > 0 || unit.length() > 16)) {
            throw new BusinessException("INVALID_INTAKE", "请填写有效的实际服用量和单位", HttpStatus.BAD_REQUEST);
        }
        BigDecimal amount = entered == null && useConfirmedPlanDose ? balance.dose() : entered;
        String actualUnit = entered == null && useConfirmedPlanDose ? balance.doseUnit() : unit;
        BigDecimal deducted = null;
        if (!stock.boxes(balance).isEmpty()) {
            deducted = stock.allocate(balance, recordId, previous, amount, actualUnit, LocalDate.now());
        } else if (balance.remaining() != null) {
            BigDecimal available = balance.remaining().add(previous == null ? BigDecimal.ZERO : previous);
            if ((balance.expiry()==null || !balance.expiry().isBefore(LocalDate.now())) && amount != null && amount.signum() > 0 && actualUnit != null && !actualUnit.isBlank()
                && PlanInventoryService.same(actualUnit,balance.stockUnit())
                && balance.stockUnit() != null) {
                deducted = amount.min(available);
            }
            if (previous != null || deducted != null) {
                jdbc.update("UPDATE medication_plans SET stock_revision=stock_revision+1,remaining_quantity=? WHERE id=?",
                    available.subtract(deducted == null ? BigDecimal.ZERO : deducted), planId);
            }
        }
        jdbc.update("UPDATE medication_records SET stock_deducted=?, actual_quantity=?, actual_unit=? WHERE id=?",
            deducted, amount, actualUnit, recordId);
        alerts.scanStockPlan(planId, LocalDate.now());
    }

    @Transactional
    public ReminderDtos.ReminderItem correctIntake(User user, String taskId, ReminderDtos.CorrectIntakeRequest req) {
        TaskRow task = lockTask(user, taskId);
        var records = jdbc.query("""
            SELECT id,actor_id,stock_deducted FROM medication_records
             WHERE reminder_task_id=? AND action IN ('TAKEN','PARTIAL') AND voided_at IS NULL
             ORDER BY actual_at DESC,id DESC LIMIT 1 FOR UPDATE
            """, (rs, index) -> new Object[]{rs.getString(1), rs.getString(2), rs.getBigDecimal(3)}, taskId);
        if (records.isEmpty() && req.undo()) return itemOf(taskId);
        if (!"COMPLETED".equals(task.status()) || records.isEmpty() || !user.getId().equals(records.get(0)[1])) {
            throw new BusinessException("INTAKE_NOT_EDITABLE", "只能更正自己已提交的服药记录", HttpStatus.CONFLICT);
        }
        Object[] record = records.get(0);
        String recordId = (String) record[0];
        BigDecimal deducted = (BigDecimal) record[2];
        if (req.undo()) {
            var balance = stock.lock(task.planId());
            if (!stock.boxes(balance).isEmpty()) {
                stock.allocate(balance, recordId, deducted, null, null, LocalDate.now());
            } else if (deducted != null && balance.remaining() != null) {
                jdbc.update("UPDATE medication_plans SET stock_revision=stock_revision+1,remaining_quantity=remaining_quantity+? WHERE id=?",
                    deducted, task.planId());
            }
            jdbc.update("UPDATE medication_records SET voided_at=CURRENT_TIMESTAMP WHERE id=?", recordId);
            reminders.updateTaskStatus(taskId, balance.active() ? "PENDING" : "CANCELLED", null);
            alerts.refreshStreak(task.profileId(), task.planId());
            alerts.scanStockPlan(task.planId(), LocalDate.now());
            jdbc.update("""
                UPDATE user_notifications SET title=?,body=? WHERE link=? AND category='SYSTEM'
                  AND title LIKE '已补录服用：%'
                """, "尚未记录服用", "原服用记录已撤销，请核对实际记录。", "/reminders/" + taskId);
        } else {
            if (req.actualQuantity() == null) {
                throw new BusinessException("INVALID_INTAKE", "请填写更正后的实际服用量", HttpStatus.BAD_REQUEST);
            }
            applyIntake(task.planId(), recordId, deducted, req.actualQuantity(), req.actualUnit(), false);
        }
        audit.record(user, req.undo() ? "INTAKE_REVOKE" : "INTAKE_CORRECT", "用药提醒", taskId, "SUCCESS", Map.of());
        return itemOf(taskId);
    }

    @Transactional
    public Map<String,Object> inventory(User user, String planId, String profileId, String medicineId, PlanInventoryService.Edit edit) {
        reminderControlPlan(user, planId);
        var p = stock.lock(planId);
        if (p==null || !p.active() || !p.profile().equals(profileId) || !p.medicine().equals(medicineId)) throw notFound();
        profiles.requirePermission(user, p.profile(), "VIEW_REMINDERS");
        if (edit!=null) {
            stock.save(p,edit,user.getId());
            if (!edit.draft()) alerts.inventoryChanged(planId,LocalDate.now());
            audit.record(user,edit.draft()?"PLAN_STOCK_DRAFT":"PLAN_STOCK_EDIT","用药计划",planId,"SUCCESS",Map.of());
            p = stock.lock(planId);
        }
        return stock.view(p,user.getId());
    }

    @Transactional
    public void refill(User user, String planId, ReminderDtos.RefillRequest req) {
        // 旧客户端只能追加一盒，不允许用补货覆盖其他批次。
        reminderControlPlan(user,planId);
        var p = stock.lock(planId);
        if (p==null || !p.active()) throw notFound();
        var boxes = new ArrayList<>(stock.existing(p));
        var quantity = validQuantity(req.quantity(), "补录数量").orElseThrow(() ->
            new BusinessException("INVALID_STOCK", "请填写补录数量", HttpStatus.BAD_REQUEST));
        boxes.add(new PlanInventoryService.Box(null,quantity,req.unit(),parseExpiryDate(req.expiryDate()),false,null,false));
        stock.save(p,new PlanInventoryService.Edit(p.revision(),boxes,p.threshold()==null?BigDecimal.valueOf(5):p.threshold(),
            p.thresholdUnit()==null?req.unit():p.thresholdUnit(),false),user.getId());
        alerts.inventoryChanged(planId, LocalDate.now());
        audit.record(user, "PLAN_STOCK_REFILL", "用药计划", planId, "SUCCESS", Map.of());
    }

    private void resolveUnrecordedNotice(String task, String title) {
        jdbc.update("""
            UPDATE user_notifications SET title=?,body='服药记录已更新。',read_at=CURRENT_TIMESTAMP
             WHERE category='SYSTEM' AND link=? AND (title LIKE '尚未记录服用：%' OR title='系统标记漏服' OR title LIKE '稍后提醒：%')
            """, title.length() > 120 ? title.substring(0, 120) : title, "/reminders/" + task);
    }

    /**
     * 延后：不是改时间，而是把原任务置为 POSTPONED、另生成一条新任务指向它。
     *
     * 为什么不用"改时间"实现：改时间会让"原本该在 08:00 吃、后来推到 08:30"这段历史消失，
     * 而这恰恰是家属和医生最需要看到的偏差。原任务保留 + 新任务承载，两者都在。
     */
    private ReminderDtos.ActionResult postpone(User user, ReminderDtos.ActionRequest req, TaskRow task,
                                               List<TaskRow> chain, TaskRow root, String actorRole) {
        int postponeCount = countPostpones(chain, root) + prefs.sentSnoozes(root.id());
        if (postponeCount >= MAX_POSTPONE_TIMES) {
            throw new BusinessException("POSTPONE_LIMIT_REACHED",
                "该提醒已延后 " + MAX_POSTPONE_TIMES + " 次，请确认服药或标记漏服", HttpStatus.CONFLICT);
        }

        if (task.planPausedAt()!=null || !"ACTIVE".equals(task.planStatus()))
            throw new BusinessException("PLAN_INACTIVE","计划已暂停或停止，不能延后提醒",HttpStatus.CONFLICT);
        int minutes = clamp(req.postponeMinutes() == null ? 30 : req.postponeMinutes(), 1, MAX_POSTPONE_MINUTES);
        LocalDateTime origin = parse(root.scheduledAt());
        LocalDateTime now = LocalDateTime.now();
        if (origin == null) throw new BusinessException("INVALID_TASK_TIME", "该提醒的时间不合法", HttpStatus.CONFLICT);

        /*
         * 漏服窗口的起点恒为**谱系根的原定时间**，不随延后往后滚。
         * 若以当前任务时间为起点，用户每次延后都会把窗口一起推后，
         * 于是"最多 2 次"形同虚设，可以无限往外挪。
         */
        int windowMinutes = prefs.warningMinutesForProfile(task.profileId());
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
        if (jdbc.queryForObject("SELECT COUNT(*) FROM reminder_alerts WHERE alert_type='MISSED_DOSE_WARNING' AND dedupe_key=?",
                Integer.class, root.id()) > 0) {
            throw new BusinessException("POSTPONE_OUT_OF_WINDOW", "本次已经发出漏服预警，不能继续延后", HttpStatus.CONFLICT);
        }
        if (target.isAfter(deadline)) {
            long left = java.time.Duration.between(now, deadline).toMinutes();
            throw new BusinessException("POSTPONE_OUT_OF_WINDOW",
                "延后不能超过 " + deadline.format(HM) + "（漏服预警时间），本剂最多还可延后 "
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

        alerts.scanStockPlan(task.planId(), LocalDate.now());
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
        TaskRow task = lockTask(user, taskId);
        if (task.planPausedAt()!=null || !"ACTIVE".equals(task.planStatus()))
            throw new BusinessException("PLAN_INACTIVE","计划已暂停或停止，不能恢复延后提醒",HttpStatus.CONFLICT);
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

        alerts.scanStockPlan(root.planId(), LocalDate.now());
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

    /* ------------------------------- 计划级操作 ------------------------------- */

    /**
     * 计划级写操作的统一前置。
     *
     * 三关缺一不可：可访问、未删除、来源必须是 OTC。
     * 医嘱来源的计划不能在提醒模块里改——那会让"医嘱内容"和"实际提醒"悄悄不一致，
     * 而医嘱是有医生签名的，绕过它直接改提醒等于架空了那条流程。
     */
    private ReminderRepository.PlanRef editablePlan(User user, String planId) {
        return reminderControlPlan(user, planId);
    }

    private ReminderRepository.PlanRef editablePlan(User user, String planId, String permission) {
        var published = reminders.lockPublication(planId);
        ReminderRepository.PlanRef plan = reminders.findPlan(planId);
        if (plan == null) {
            throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划不存在", HttpStatus.NOT_FOUND);
        }
        if (permission != null) {
            profiles.requirePermission(user, plan.profileId(), permission);
        } else {
            // 调用方会在计算实际变更字段后按字段要求具体权限，这里先确认基本的读取资格
            profiles.requirePermission(user, plan.profileId(), "VIEW_REMINDERS");
        }
        if (published != null && published.sender()!=null)
            profiles.requirePermission(user,plan.profileId(),"VIEW_REMINDERS");
        if (plan.deletedAt() != null) {
            throw new BusinessException("PLAN_DELETED", "该用药计划已删除，不能再修改", HttpStatus.CONFLICT);
        }
        if (published == null || !published.active()) {
            throw new BusinessException("PLAN_STOPPED", "该计划已停止，不能重新排期", HttpStatus.CONFLICT);
        }
        if (!"SELF_OTC".equals(plan.sourceType()) && !"GUARDIAN_OTC".equals(plan.sourceType())) {
            throw new BusinessException("PLAN_NOT_EDITABLE", "来自医嘱的提醒不能直接修改，请由医生改版医嘱", HttpStatus.FORBIDDEN);
        }
        return plan;
    }

    /**
     * 计划暂停/恢复/停止提醒的日常控制前置：
     * 被照护人本人始终可以停止自己的提醒；照护人需持有「提醒设置」授权。
     */
    private ReminderRepository.PlanRef reminderControlPlan(User user, String planId) {
        var published = reminders.lockPublication(planId);
        ReminderRepository.PlanRef plan = reminders.findPlan(planId);
        if (plan == null) {
            throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划不存在", HttpStatus.NOT_FOUND);
        }
        profiles.requireReminderControl(user, plan.profileId());
        if (published != null && published.sender() != null)
            profiles.requirePermission(user, plan.profileId(), "VIEW_REMINDERS");
        if (plan.deletedAt() != null) {
            throw new BusinessException("PLAN_DELETED", "该用药计划已删除，不能再修改", HttpStatus.CONFLICT);
        }
        if (published == null || !published.active()) {
            throw new BusinessException("PLAN_STOPPED", "该计划已停止，不能重新排期", HttpStatus.CONFLICT);
        }
        if (!"SELF_OTC".equals(plan.sourceType()) && !"GUARDIAN_OTC".equals(plan.sourceType())) {
            throw new BusinessException("PLAN_NOT_EDITABLE", "来自医嘱的提醒不能直接修改，请由医生改版医嘱", HttpStatus.FORBIDDEN);
        }
        return plan;
    }

    // 旧日历、单次提醒和旧编辑入口也必须经过接收人确认。
    private void requireDirectEdit(String id) {
        if (reminders.lockPublication(id).sender() != null)
            throw new BusinessException("PLAN_CONFIRM_REQUIRED","请在计划详情提交新版本，由接收人核对后生效",HttpStatus.CONFLICT);
    }

    @Transactional
    public ReminderDtos.UpdatePlanMedicineResponse updatePlanMedicine(User user, String planId, String medicineId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "EDIT_PLAN_MEDICINE");
        requireDirectEdit(plan.id());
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

        if (!Set.of("OTC", "PRESCRIPTION").contains(medicine.categoryType())) {
            throw new BusinessException("MEDICINE_CATEGORY_UNSUPPORTED", "该药品分类不支持调整，请先联系管理员维护药品资料", HttpStatus.FORBIDDEN);
        }

        var original = stock.lock(planId);
        if (!stock.existing(original).isEmpty())
            throw new BusinessException("PLAN_HAS_STOCK","该计划已登记库存，不能将药盒转给另一种药品",HttpStatus.CONFLICT);
        jdbc.update("UPDATE medication_plans SET stock_revision=stock_revision+1 WHERE id=?",planId);
        reminders.updatePlanMedicine(planId, medicineId);
        audit.record(user, "REMINDER_PLAN_MEDICINE_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("from", plan.medicineName(), "to", medicine.displayName()));

        return new ReminderDtos.UpdatePlanMedicineResponse(planId, true, medicine.displayName(), plan.medicineName());
    }

    @Transactional
    public ReminderDtos.DeletePlanResult deletePlan(User user, String planId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "DELETE_OWN_REMINDER");
        requireDirectEdit(plan.id());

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

        alerts.scanStockPlan(planId, LocalDate.now());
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
        return pausePlan(user,planId,null);
    }

    @Transactional
    public ReminderDtos.PausePlanResult pausePlan(User user, String planId, String profileId) {
        ReminderRepository.PlanRef plan = reminderControlPlan(user, planId);
        if (profileId != null && !profileId.equals(plan.profileId())) throw notFound();
        if (!reminders.isReminderEnabled(planId)) {
            throw new BusinessException("PLAN_NOT_ENABLED", "该计划尚未开启提醒，无需暂停", HttpStatus.CONFLICT);
        }
        if (plan.pausedAt() != null) {
            throw new BusinessException("PLAN_ALREADY_PAUSED", "该计划已处于暂停状态", HttpStatus.CONFLICT);
        }
        reminders.pausePlan(planId);
        int cancelled = reminders.cancelFuturePendingTasks(planId);
        cancelOrphanPostponements(planId);

        alerts.scanStockPlan(planId, LocalDate.now());
        audit.record(user, "REMINDER_PLAN_PAUSE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "cancelled", cancelled));
        return new ReminderDtos.PausePlanResult(planId, plan.medicineName(), cancelled);
    }

    /**
     * 紧急停止本计划的后续提醒：只关闭提醒开关并作废未来待服任务，
     * 不删除计划、不改预设时间/剂量/周期、不删历史服药记录。
     * 明确提示：停止提醒不代表停止用药。
     */
    @Transactional
    public Map<String, Object> stopPlan(User user, String planId, String profileId) {
        ReminderRepository.PlanRef plan = reminderControlPlan(user, planId);
        if (profileId != null && !profileId.equals(plan.profileId())) throw notFound();
        int cancelled = 0;
        if (reminders.isReminderEnabled(planId)) {
            jdbc.update("UPDATE medication_plans SET reminder_enabled=0, paused_at=NULL WHERE id=?", planId);
            cancelled = reminders.cancelFuturePendingTasks(planId);
            cancelOrphanPostponements(planId);
            alerts.scanStockPlan(planId, LocalDate.now());
        }
        audit.record(user, "REMINDER_PLAN_STOP_REMINDER", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "cancelled", cancelled, "note", "仅停止提醒，不代表停止用药"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("medicineName", plan.medicineName());
        result.put("reminderEnabled", false);
        result.put("cancelledTasks", cancelled);
        result.put("message", "已停止本计划的后续提醒。停止提醒不代表停止用药，请按医嘱继续用药；如需重新开启，可在计划列表操作。");
        return result;
    }

    // 延后会产生新任务。未来载体作废后，不能让已无待办的 POSTPONED 根继续占用今日计数。
    private void cancelOrphanPostponements(String planId) {
        var tasks = reminders.findTasksOfPlans(List.of(planId));
        var lineage = Lineage.of(tasks);
        for (var task : tasks) {
            if (!"POSTPONED".equals(task.status())) continue;
            if (lineage.chain(task).stream().allMatch(node ->
                "CANCELLED".equals(node.status()) || "POSTPONED".equals(node.status()))) {
                jdbc.update("UPDATE reminder_tasks SET status='CANCELLED',postponed_until=NULL WHERE id=? AND status='POSTPONED'",task.id());
            }
        }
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
        return resumePlan(user,planId,null);
    }

    @Transactional
    public ReminderDtos.ResumePlanResult resumePlan(User user, String planId, String profileId) {
        ReminderRepository.PlanRef plan = reminderControlPlan(user, planId);
        if (profileId != null && !profileId.equals(plan.profileId())) throw notFound();
        if (plan.pausedAt() == null) {
            throw new BusinessException("PLAN_NOT_PAUSED", "该计划未暂停，无需恢复", HttpStatus.CONFLICT);
        }
        if (!reminders.isReminderEnabled(planId)) {
            throw new BusinessException("PLAN_NOT_ENABLED", "该计划尚未开启提醒", HttpStatus.CONFLICT);
        }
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

        planConflicts.requireNoOverlap(plan.profileId(), plan.medicineId(), plan.medicineName(),
            start, durationDays, intervalDays, times, plan.id());
        reminders.clearPausedAt(planId);
        Reconcile reconcile = reconcile(user, plan, times, intervalDays, durationDays, start, "恢复计划", false);

        alerts.scanStockPlan(planId, LocalDate.now());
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
        return enablePlan(user,planId,null);
    }

    @Transactional
    public ReminderDtos.ResumePlanResult enablePlan(User user, String planId, String profileId) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "MANAGE_REMINDER_SETTINGS");
        return enablePlanCore(user, plan, profileId);
    }

    /**
     * 照护交接确认时开启计划：接收人刚刚在交接流程中确认了提醒安排，
     * 授权依据是照护人已获授的代录/计划共享权限与接收人的本次确认，不再要求接收人
     * 另行取得「自行修改」例外授权；但仍校验计划可用性与基本归属。
     */
    @Transactional
    public ReminderDtos.ResumePlanResult enablePlanForCareHandoff(User recipient, String planId) {
        var published = reminders.lockPublication(planId);
        ReminderRepository.PlanRef plan = reminders.findPlan(planId);
        if (plan == null) throw new BusinessException("REMINDER_PLAN_NOT_FOUND", "该用药计划不存在", HttpStatus.NOT_FOUND);
        if (plan.deletedAt() != null) throw new BusinessException("PLAN_DELETED", "该用药计划已删除，不能再修改", HttpStatus.CONFLICT);
        if (published == null || !published.active())
            throw new BusinessException("PLAN_STOPPED", "该计划已停止，不能重新排期", HttpStatus.CONFLICT);
        return enablePlanCore(recipient, plan, null);
    }

    private ReminderDtos.ResumePlanResult enablePlanCore(User user, ReminderRepository.PlanRef plan, String profileId) {
        String planId = plan.id();
        if (profileId != null && !profileId.equals(plan.profileId())) throw notFound();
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

        planConflicts.requireNoOverlap(plan.profileId(), plan.medicineId(), plan.medicineName(),
            start, durationDays, intervalDays, times, plan.id());
        reminders.setReminderEnabled(planId, true);
        Reconcile reconcile = reconcile(user, plan, times, intervalDays, durationDays, start, "开启提醒", false);
        if (jdbc.queryForList("SELECT id FROM reminder_tasks WHERE plan_id=? AND status='PENDING' AND scheduled_at>=?",
                planId, LocalDateTime.now()).isEmpty()) {
            throw new BusinessException("PLAN_NO_FUTURE_DOSE", "没有可提醒的未来服药时点，请核对日期和时间后重试", HttpStatus.CONFLICT);
        }

        alerts.scanStockPlan(planId, LocalDate.now());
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
        ReminderRepository.PlanRef plan = editablePlan(user, task.planId(), null);
        requireDirectEdit(plan.id());

        if ("COMPLETED".equals(task.status())) {
            throw new BusinessException("ALREADY_RECORDED", "该提醒已记录过服药，不能再改时间", HttpStatus.CONFLICT);
        }
        if ("CANCELLED".equals(task.status())) {
            throw new BusinessException("TASK_CANCELLED", "该提醒已被取消，不能再改时间", HttpStatus.CONFLICT);
        }

        List<String> changes = new ArrayList<>();
        LocalDateTime current = parse(task.scheduledAt());
        String time = blankToNull(req.time());
        LocalDateTime next = null;
        boolean timeChanged = false;
        if (time != null && current != null) {
            next = LocalDateTime.of(current.toLocalDate(), LocalTime.parse(normalizeTimes(List.of(time)).get(0)));
            timeChanged = !next.equals(current);
        }
        String dosage = blankToNull(req.dosageText());
        boolean dosageChanged = dosage != null && !dosage.equals(task.dosageText());

        // 按实际发生变化的字段逐项鉴权：改时间需要「服药时间/周期」授权，改剂量需要「计划药品」授权
        if (timeChanged) profiles.requirePermission(user, plan.profileId(), "EDIT_PLAN_SCHEDULE");
        if (dosageChanged) profiles.requirePermission(user, plan.profileId(), "EDIT_PLAN_MEDICINE");

        if (timeChanged) {
            if (reminders.taskExistsAt(plan.id(), next)) {
                throw new BusinessException("TIME_TAKEN", "该时间点已存在一条记录，请选择其它时间", HttpStatus.CONFLICT);
            }
            reminders.updateTaskSchedule(task.id(), next);
            changes.add("服药时间：" + current.format(HM) + " → " + next.format(HM));
        }
        if (dosageChanged) {
            reminders.updatePlanDosage(plan.id(), dosage);
            changes.add("剂量：" + task.dosageText() + " → " + dosage);
        }

        if (changes.isEmpty()) {
            return new ReminderDtos.UpdateTaskResponse(itemOf(task.id()), false, List.of());
        }
        alerts.scanStockPlan(task.planId(), LocalDate.now());
        audit.record(user, "REMINDER_TASK_UPDATE", "用药提醒", task.id(), "SUCCESS",
            Map.of("medicineName", task.medicineName(), "changes", changes));
        return new ReminderDtos.UpdateTaskResponse(itemOf(task.id()), true, changes);
    }

    /** 改计划的服药时间点（可同时改剂量） */
    @Transactional
    public ReminderDtos.UpdatePlanResult updatePlan(User user, String planId, ReminderDtos.UpdatePlanRequest req) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, null);
        requireDirectEdit(plan.id());
        List<TaskRow> all = reminders.findTasksOfPlans(List.of(planId));
        TaskRow sample = all.isEmpty() ? null : all.get(0);
        ReminderRepository.PlanSchedule schedule = reminders.findPlanSchedule(planId);
        List<String> times = normalizeTimes(req.times());
        List<String> oldTimes = timesFromRule(planId);
        if (oldTimes.isEmpty()) oldTimes = timesOf(all);
        int intervalDays = ruleInt(schedule.scheduleRule(), "intervalDays",
            sample == null || sample.intervalDays() == null ? 1 : sample.intervalDays());
        LocalDate start = orToday(schedule.startDate());
        int durationDays = sample == null ? scheduleDuration(schedule) : durationOf(sample);

        List<String> changes = new ArrayList<>();
        boolean timesChanged = !new HashSet<>(oldTimes).equals(new HashSet<>(times));
        boolean dosageChanged = blankToNull(req.dosageText()) != null
            && (sample == null || !blankToNull(req.dosageText()).equals(sample.dosageText()));
        if (timesChanged) profiles.requirePermission(user, plan.profileId(), "EDIT_PLAN_SCHEDULE");
        if (dosageChanged) profiles.requirePermission(user, plan.profileId(), "EDIT_PLAN_MEDICINE");

        if (timesChanged) {
            changes.add("服药时间：" + String.join("、", oldTimes) + " → " + String.join("、", times));
        }
        String dosage = blankToNull(req.dosageText());
        if (dosageChanged) {
            reminders.updatePlanDosage(planId, dosage);
            changes.add(sample == null ? "更新剂量" : "剂量：" + sample.dosageText() + " → " + dosage);
        }

        if (!timesChanged && !dosageChanged) {
            return new ReminderDtos.UpdatePlanResult(planId, false, List.of(), 0, 0, 0, List.of());
        }
        Reconcile reconcile = timesChanged
            ? editSchedule(user, plan, times, intervalDays, durationDays, start, "调整计划", false)
            : new Reconcile(0, 0, 0, List.of());

        alerts.scanStockPlan(planId, LocalDate.now());
        audit.record(user, "REMINDER_PLAN_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "changes", changes));
        return new ReminderDtos.UpdatePlanResult(planId, true, changes,
            reconcile.added(), reconcile.restored(), reconcile.cancelled(), reconcile.keptFacts());
    }

    /** 调整周期：改持续天数与服药间隔，排期随之重算 */
    @Transactional
    public ReminderDtos.UpdateCycleResult updateCycle(User user, String planId, ReminderDtos.UpdateCycleRequest req) {
        ReminderRepository.PlanRef plan = editablePlan(user, planId, "EDIT_PLAN_SCHEDULE");
        requireDirectEdit(plan.id());
        List<TaskRow> all = reminders.findTasksOfPlans(List.of(planId));
        TaskRow sample = all.isEmpty() ? null : all.get(0);
        ReminderRepository.PlanSchedule schedule = reminders.findPlanSchedule(planId);
        List<String> times = timesFromRule(planId);
        if (times.isEmpty()) times = timesOf(all);
        LocalDate start = orToday(schedule.startDate());
        int oldInterval = ruleInt(schedule.scheduleRule(), "intervalDays",
            sample == null || sample.intervalDays() == null ? 1 : sample.intervalDays());
        int oldDuration = sample == null ? scheduleDuration(schedule) : durationOf(sample);

        int durationDays = clamp(req.durationDays(), 1, MAX_DURATION_DAYS);
        int intervalDays = req.intervalDays() == null ? oldInterval : clamp(req.intervalDays(), 1, MAX_INTERVAL_DAYS);

        if (durationDays == oldDuration && intervalDays == oldInterval) {
            return new ReminderDtos.UpdateCycleResult(planId, false, start.toString(), durationDays,
                intervalDays, 0, 0, 0, List.of());
        }
        // 没有任何时间点的计划不该存在；真遇到也要能继续，而不是抛空指针
        List<String> safeTimes = times.isEmpty() ? List.of("08:00") : times;

        Reconcile reconcile = editSchedule(user, plan, safeTimes, intervalDays, durationDays, start, "调整周期", false);
        alerts.scanStockPlan(planId, LocalDate.now());
        audit.record(user, "REMINDER_PERIOD_UPDATE", "用药提醒", planId, "SUCCESS",
            Map.of("medicineName", plan.medicineName(), "durationDays", durationDays, "intervalDays", intervalDays));

        return new ReminderDtos.UpdateCycleResult(planId, true, start.toString(), durationDays, intervalDays,
            reconcile.added(), reconcile.restored(), reconcile.cancelled(), reconcile.keptFacts());
    }

    // 同一个计划就地换版，避免重建库存。只处理切换时刻之后的安排。
    void applyRevision(User actor, ReminderRepository.PlanRef plan, com.example.medremind.dto.PlanImportDtos.Candidate next) {
        LocalDate start = LocalDate.parse(next.startDate());
        LocalDate end = start.plusDays(next.durationDays()-1L);
        planConflicts.requireNoOverlap(plan.profileId(), plan.medicineId(), plan.medicineName(),
            start, next.durationDays(), next.intervalDays(), normalizeTimes(next.times()), plan.id());
        reminders.updatePlanDosage(plan.id(),next.dosageText());
        jdbc.update("UPDATE medication_plans SET dose_amount=?,dose_unit=? WHERE id=?",
            next.doseAmount(),next.doseAmount()==null?null:next.doseUnit().trim(),plan.id());
        editSchedule(actor,plan,normalizeTimes(next.times()),next.intervalDays(),next.durationDays(),start,"确认新版本",true);
        jdbc.update("UPDATE medication_plans SET plan_revision=plan_revision+1 WHERE id=?",plan.id());
        alerts.scanStockPlan(plan.id(),LocalDate.now());
        audit.record(actor,"PLAN_REVISION_APPLY","用药计划",plan.id(),"SUCCESS",Map.of());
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
    private Reconcile editSchedule(User user, ReminderRepository.PlanRef plan, List<String> times,
                                   int intervalDays, int durationDays, LocalDate start, String reason, boolean futureOnly) {
        if (plan.pausedAt() == null && reminders.isReminderEnabled(plan.id())) {
            return reconcile(user, plan, times, intervalDays, durationDays, start, reason, futureOnly);
        }
        reminders.updatePlanSchedule(plan.id(), scheduleRule(times, intervalDays, durationDays),
            frequencyLabel(intervalDays, times.size()), start, start.plusDays(durationDays - 1L));
        return new Reconcile(0, 0, 0, List.of());
    }

    private Reconcile reconcile(User user, ReminderRepository.PlanRef plan, List<String> times,
                                int intervalDays, int durationDays, LocalDate start, String reason, boolean futureOnly) {
        LocalDate today = LocalDate.now();
        LocalDate end = start.plusDays(durationDays - 1L);

        Set<LocalDateTime> expected = new LinkedHashSet<>();
        for (int offset = 0; offset < durationDays; offset += intervalDays) {
            LocalDate date = start.plusDays(offset);
            if (date.isBefore(today)) continue;   // 过去的日子由下面的"多余待办"分支处理
            for (String time : times) expected.add(LocalDateTime.of(date, LocalTime.parse(time)));
        }

        LocalDateTime now = LocalDateTime.now();
        if (futureOnly) expected.removeIf(at -> !at.isAfter(now));
        int cancelled = 0; int restored = 0;
        List<String> keptFacts = new ArrayList<>();

        for (TaskRow row : reminders.findTasksOfPlans(List.of(plan.id()))) {
            LocalDateTime at = parse(row.scheduledAt());
            if (futureOnly && at != null && !at.isAfter(now)) continue;
            boolean stillExpected = at != null && expected.remove(at);

            if (stillExpected) {
                /*
                 * 排期结果里仍然有这个时点：若它当前是作废状态，说明"缩短周期/改间隔时被砍掉、
                 * 现在又排回来了"——复活它，而不是在下面当成缺失时点去新建。
                 * 一开始漏了这一支：作废行被当作"该留的"直接跳过，
                 * 于是延长周期后剂次凭空消失（added=0、restored=0），列表里少了好几剂却没有任何报错。
                 */
                if ("CANCELLED".equals(row.status())) {
                    jdbc.update("""
                        UPDATE reminder_tasks SET status=?,postponed_until=NULL,source_task_id=NULL
                        WHERE id=? AND status='CANCELLED'
                        """, !at.isAfter(now) ? "SKIPPED" : "PENDING", row.id());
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
            cancelled += jdbc.update("""
                UPDATE reminder_tasks SET status='CANCELLED',postponed_until=NULL
                WHERE id=? AND status IN ('PENDING','POSTPONED')
                """, row.id());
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

        if (cancelled > 0) cancelOrphanPostponements(plan.id());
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
            // 采用扫描后写入的状态，不能根据本地时间提前标记。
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
        boolean authorized = profiles.hasPermission(user, target, "EDIT_PLAN_MEDICINE")
            || profiles.hasPermission(user, target, "EDIT_PLAN_SCHEDULE")
            || profiles.hasPermission(user, target, "MANAGE_REMINDER_SETTINGS");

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
            String block = blockReason(sample, authorized, own && profiles.isCareManaged(target));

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

    /** 仅显示已记录的状态，经过宽限期也不推断实际未服药。 */
    static String calendarStatus(String status, String rootScheduledAt, LocalDateTime now, int windowMinutes) {
        return status;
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
    private String blockReason(TaskRow sample, boolean authorized, boolean caredRestricted) {
        if (sample.deletedAt() != null) return "该用药计划已删除，不能再修改";
        if (!"ACTIVE".equals(sample.planStatus())) return "该计划已停止，保留历史记录";
        if (!"SELF_OTC".equals(sample.sourceType()) && !"GUARDIAN_OTC".equals(sample.sourceType())) {
            return "来自医嘱的提醒不能直接修改，请由医生改版医嘱";
        }
        if (authorized) return null;
        return caredRestricted ? "该档案处于照护管理中，请先联系照护人授权后再修改" : "当前账号无权编辑该计划";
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
        // 写操作的响应不猜测代记授权，读取列表和详情时按会话独立计算。
        return toItem(row, lineage, false, 0, false);
    }

    private ReminderDtos.ReminderItem toItem(TaskRow row, Lineage lineage, boolean canRecord, int warning, boolean canCorrect) {
        List<TaskRow> chain = lineage.chain(row);
        TaskRow root = chain.get(0);

        // 已延后次数 = 谱系里除根之外、且未作废的节点数。作废的延后不占次数，
        // 否则用户取消一次延后就会发现"次数没还回来"。
        int postponeCount = (int) chain.stream()
            .filter(node -> !node.id().equals(root.id()))
            .filter(node -> !"CANCELLED".equals(node.status()))
            .count();

        LocalDateTime original = parse(root.scheduledAt());
        int automatic = canRecord && "PENDING".equals(row.status()) && original != null && !original.isAfter(LocalDateTime.now())
            ? prefs.sentSnoozes(root.id()) : 0;
        CancelInfo cancel = cancelInfo(root, chain);

        return new ReminderDtos.ReminderItem(
            row.id(), row.planId(), row.profileId(), row.medicineId(), row.medicineName(),
            row.dosageText(), row.frequencyText(), row.sourceType(), sourceLabel(row),
            row.scheduledAt(), row.status(), row.postponedUntil(), lineage.parentOf(row) == null ? null : row.sourceTaskId(),
            row.startDate(), row.durationDays(), row.intervalDays(),
            row.profileName(),
            postponeCount, Math.max(0, MAX_POSTPONE_TIMES - postponeCount - automatic),
            root.scheduledAt(), cancel.targetAt(), cancel.allowed(), cancel.reason(),
            row.startDate(), planDurationDays(row), row.intervalDays() == null ? 1 : row.intervalDays(),
            row.deletedAt(), row.planPausedAt(), canRecord, canCorrect,
            warning > 0 && original!=null ? original.plusMinutes(warning).toString() : null);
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
            case "SELF_OTC" -> "本人添加的用药提醒";
            case "GUARDIAN_OTC" -> "亲友／照护人" + or(row.creatorName(), "其他成员") + "代录的用药提醒";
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
                TaskRow parent = lineage.parentOf(task);
                if (parent != null) {
                    lineage.children.computeIfAbsent(task.sourceTaskId(), k -> new ArrayList<>()).add(task);
                }
            });
            return lineage;
        }

        private TaskRow parentOf(TaskRow task) {
            TaskRow parent = byId.get(task.sourceTaskId());
            return parent != null && parent.planId().equals(task.planId())
                && parent.profileId().equals(task.profileId()) ? parent : null;
        }

        /** 沿 source_task_id 回溯到根；带已访问集合，脏数据成环时不会死循环 */
        private String rootIdOf(TaskRow task) {
            String id = task.id();
            Set<String> seen = new HashSet<>();
            while (seen.add(id)) {
                TaskRow current = byId.get(id);
                if (current == null || parentOf(current) == null) return id;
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

    /** 范围下界：YYYY-MM-DD → 当天 00:00；空或非法时回落到今天（保持今日待办口径） */
    private static LocalDateTime fromDate(String value) {
        if (value == null || value.isBlank()) return LocalDate.now().atStartOfDay();
        try {
            return LocalDate.parse(value.trim()).atStartOfDay();
        } catch (Exception ignored) {
            return LocalDate.now().atStartOfDay();
        }
    }
}
