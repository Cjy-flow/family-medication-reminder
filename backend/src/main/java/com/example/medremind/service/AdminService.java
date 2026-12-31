package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.AdminRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.RoleRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.cache.annotation.CacheEvict;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 管理后台的业务逻辑：安全告警、用户管理、审计日志。
 *
 * 这个类做三件事：读、翻译（代码值 → 中文、JSON 摘要 → 一句话）、以及在权限边界上的两次写入。
 * 权限判定不在这里，也不在 controller 上——它只有一处实现，就是 SecurityConfig 的路径规则。
 */
@Service
public class AdminService {

    /**
     * 告警类型字典。
     *
     * 逐条列出而不是按前缀拼：类型文案是给管理员看的判断依据，
     * 拼错了不会报错，只会让人把两类不同的安全问题当成一类。
     */
    private static final Map<String, String> ALARM_TYPE_LABELS = Map.of(
        "UNAUTHORIZED_WRITE_ATTEMPT", "越权写入尝试",
        "SPECIAL_MEDICINE_PROOF_INCOMPLETE", "特殊药品证明信息不完整",
        "SPECIAL_MEDICINE_SELF_INPUT_BLOCKED", "普通用户输入特殊药品被阻止",
        "MEDICINE_PLAN_DUPLICATED", "同一药品存在重复用药计划",
        "PERMISSION_DENIED", "越权访问被拒绝");

    /** 处置动作文案，与 frontend/src/mock/dataset.js 的 alarmActionLabels 保持一致 */
    private static final Map<String, String> ALARM_ACTION_LABELS = Map.of(
        "START_PROCESSING", "开始处理",
        "CLOSE", "关闭告警",
        "MARK_FALSE_POSITIVE", "标记误报",
        "ESCALATE", "升级处理",
        "KEEP_RESTRICTED", "保持限制",
        "LIFT_RESTRICTION", "解除限制");

    /** 与 alarm_actions 的 CHECK 约束保持一致；这里是处置动作的白名单 */
    private static final Set<String> ALARM_ACTIONS = ALARM_ACTION_LABELS.keySet();

    /**
     * 动作 → 处置后的状态。
     *
     * 不含 LIFT_RESTRICTION：解除限制只是把限制关掉，
     * 告警本身仍停在被处置时的状态——把它顺手改成"处理中"会让"谁在跟这件事"变得含糊。
     */
    private static final Map<String, String> NEXT_STATUS = Map.of(
        "START_PROCESSING", "PROCESSING",
        "CLOSE", "CLOSED",
        "MARK_FALSE_POSITIVE", "FALSE_POSITIVE",
        "ESCALATE", "ESCALATED",
        "KEEP_RESTRICTED", "PROCESSING");

    /**
     * 动作 → 处置后的限制开关。
     *
     * 不在这张表里的动作（开始处理）保持原值：开始处理只是接管，
     * 并不代表之前施加的限制该不该继续——那是由风险判断决定的，不是由"点了开始"决定的。
     */
    private static final Map<String, Boolean> RESTRICTION_AFTER = Map.of(
        "CLOSE", false,
        "MARK_FALSE_POSITIVE", false,
        "LIFT_RESTRICTION", false,
        "ESCALATE", true,
        "KEEP_RESTRICTED", true);

    /** 与 security_alarms 的 CHECK 约束保持一致；这里是筛选入参的白名单 */
    private static final Set<String> ALARM_STATUSES =
        Set.of("PENDING", "PROCESSING", "CLOSED", "FALSE_POSITIVE", "ESCALATED");
    private static final Set<String> RISK_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");

    /** 与 audit_logs 的 CHECK 约束保持一致 */
    private static final Set<String> AUDIT_RESULTS = Set.of("SUCCESS", "DENIED", "FAILED");

    /**
     * 投递台账筛选白名单，与 ReminderDispatch / ReminderDeliveryScheduler 写入的取值保持一致：
     * IN_APP / SMS / SMS_DEMO / WECHAT。新增渠道时必须同时改这里，否则管理端筛不到新渠道。
     */
    private static final Set<String> DELIVERY_CHANNELS = Set.of("IN_APP", "SMS", "SMS_DEMO", "WECHAT");
    /** 与前端 channels.js 的 STATUS_LABELS 一致：覆盖排队、受理、模拟、跳过与失败 */
    private static final Set<String> DELIVERY_STATUSES =
        Set.of("CREATED", "PENDING", "SENDING", "ACCEPTED", "SENT", "DELIVERED",
               "SIMULATED", "FAILED", "SKIPPED");

    /** 审计日志单页上限。审计表只增不减，不设上限的 pageSize 早晚会把服务打满 */
    private static final int MAX_PAGE_SIZE = 100;

    /** 发起人已不存在（账号被删）或本就没有发起人（系统动作）时的展示名 */
    private static final String SYSTEM_ACTOR = "系统";

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final AdminRepository repository;
    private final AuditService audit;
    private final ObjectMapper objectMapper;
    /** 重置密码要落哈希，不能存明文——与注册/改密用的是同一个编码器 */
    private final PasswordEncoder encoder;
    /** 登录页提交的重置申请：列表上要标出来，重置完要关掉 */
    private final PasswordResetService passwordResets;
    private final UserRepository users;
    private final RoleRepository roles;
    /** 注销账号时按外键依赖顺序清理数据，见 AccountDeletionService */
    private final AccountDeletionService accountDeletion;
    /** 审批/复核结果要留一份站内消息，申请人不必靠刷新页面猜结果 */
    private final NotificationService notifications;

    public AdminService(org.springframework.jdbc.core.JdbcTemplate jdbc, AdminRepository repository, AuditService audit, ObjectMapper objectMapper,
                        PasswordEncoder encoder,
                        PasswordResetService passwordResets, UserRepository users, RoleRepository roles,
                        AccountDeletionService accountDeletion, NotificationService notifications) {
        this.jdbc=jdbc;
        this.repository = repository;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.encoder = encoder;
        this.passwordResets = passwordResets;
        this.users = users;
        this.roles = roles;
        this.accountDeletion = accountDeletion;
        this.notifications = notifications;
    }

    /* ---------------------------------- 告警 ---------------------------------- */

    @Transactional(readOnly = true)
    public List<AdminDtos.AlarmItem> alarms(String status, String riskLevel) {
        String statusFilter = requireEnum(status, ALARM_STATUSES, "告警状态");
        String riskFilter = requireEnum(riskLevel, RISK_LEVELS, "风险等级");

        List<AdminRepository.AlarmRow> rows = repository.findAlarms(statusFilter, riskFilter);
        Map<String, List<AdminRepository.AlarmActionRow>> actions =
            repository.findActionsByAlarmIds(rows.stream().map(AdminRepository.AlarmRow::id).toList());

        return rows.stream()
            .map(row -> toItem(row, actions.getOrDefault(row.id(), List.of())))
            .toList();
    }

    /**
     * 处置安全告警。
     *
     * 状态流转、限制开关、处置记录与审计写在同一个事务里：四者描述的是同一次处置，
     * 分开提交就会出现"处置记录写了、状态没变"这类中间态，
     * 而管理页正是靠这几项一起判断风险有没有受控。
     */
    @Transactional
    public AdminDtos.AlarmItem alarmAction(User operator, String alarmId, String action, String resultNote) {
        String code = requireEnum(action, ALARM_ACTIONS, "处置动作");
        String note = requireText(resultNote, "处置说明", 1000);

        AdminRepository.AlarmRow current = repository.findAlarmById(alarmId)
            .orElseThrow(() -> new BusinessException("ALARM_NOT_FOUND", "告警不存在", HttpStatus.NOT_FOUND));

        // 已关闭的告警拒绝再次处置（升级处理除外）：关闭意味着这件事已有结论，
        // 允许随手再改状态，"已处置"就不再说明任何问题。
        if ("CLOSED".equals(current.status()) && !"ESCALATE".equals(code)) {
            throw new BusinessException("ALARM_ALREADY_CLOSED", "已关闭的告警不能重复处置", HttpStatus.CONFLICT);
        }

        String nextStatus = NEXT_STATUS.getOrDefault(code, current.status());
        boolean restricted = RESTRICTION_AFTER.getOrDefault(code, current.restrictionActive());

        if (repository.updateAlarmState(alarmId, current.status(), nextStatus, restricted) == 0) {
            throw new BusinessException("ALARM_CONCURRENT_MODIFIED",
                "该告警刚被其他人处置过，请刷新后重试", HttpStatus.CONFLICT);
        }
        repository.insertAlarmAction(alarmId, operator.getId(), code, note);

        audit.record(operator, "ALARM_ACTION", "安全告警", alarmId, "SUCCESS", Map.of(
            "targetName", alarmId + " · " + alarmTypeLabel(current.alarmType()),
            "detail", ALARM_ACTION_LABELS.getOrDefault(code, code) + "：" + note));

        return loadAlarm(alarmId);
    }

    /* -------------------------------- 用户清单 -------------------------------- */

    /** 角色代码 → 中文。只用于展示，权限判定永远看代码 */
    private static final Map<String, String> ROLE_LABELS = Map.of(
        "ADMIN", "管理员",
        "DOCTOR", "医生",
        "USER", "普通用户");

    /**
     * 重置后的固定初始密码。
     *
     * 按需求定为一个所有人共用的常量，登录后由 must_change_password 强制改密。
     * 这是原型里的教学简化，代价必须说清楚：任何知道这个常量的人，
     * 都能登录到"刚被重置、本人还没改密"的账号。所以这套流程的安全性
     * 完全压在两点上——重置只由管理员发起，且改密标记在后端硬拦（见 PasswordChangeRequiredFilter）。
     * 真要上线，这里应换成每次随机生成、只回显一次。
     */
    private static final String INITIAL_PASSWORD = "11112222";

    @Transactional(readOnly = true)
    public List<AdminDtos.UserItem> users() {
        // 一次取出"谁提交过申请"，避免为每一行再查一次
        var pending = passwordResets.pendingUserIds();
        return repository.findUsers().stream()
            .map(row -> toItem(row, pending.contains(row.id())))
            .toList();
    }

    /**
     * 把用户的密码重置为固定初始密码（11112222）。
     *
     * 几个刻意的取舍：
     * 1. 初始密码是常量，所以"密码是什么"不再是需要转达的秘密，管理端也不必
     *    把一串随机字符显示给人抄。真正起保护作用的是 must_change_password：
     *    用它登录后除了改密什么都不能做，改完这个常量就不再有效。
     * 2. 库里仍然只存 BCrypt 哈希，审计日志也**不记**密码——审计表只增不减，
     *    把可用的登录凭据写进去，等于永久留了一份钥匙。
     * 3. 不允许管理员重置自己：那会把自己锁进"必须先改密"的流程，
     *    而固定初始密码意味着任何知道这个常量的人都能进这个账号，风险更大。
     */
    @Transactional
    public AdminDtos.ResetPasswordResult resetPassword(User operator, String userId) {
        AdminRepository.UserRow target = repository.findUserById(userId)
            .orElseThrow(() -> new BusinessException("USER_NOT_FOUND", "用户不存在", HttpStatus.NOT_FOUND));

        if (operator.getId().equals(target.id())) {
            throw new BusinessException("RESET_SELF_BLOCKED",
                "不能重置自己的密码，请到「个人资料」里修改", HttpStatus.CONFLICT);
        }

        if (repository.resetPassword(target.id(), encoder.encode(INITIAL_PASSWORD)) == 0) {
            throw new BusinessException("USER_NOT_FOUND", "用户不存在", HttpStatus.NOT_FOUND);
        }

        // 申请已满足：登录页那条"我要重置密码"同步关掉，否则列表上会一直挂着"已申请"
        passwordResets.resolve(target.id(), operator.getId());

        audit.record(operator, "USER_PASSWORD_RESET", "用户账号", target.id(), "SUCCESS", Map.of(
            "targetName", target.username() + " · " + orUnbound(target.displayName()),
            "detail", "已重置为初始密码，用户下次登录须先修改"));

        // 回显给管理端只是为了让他能原样转告，不构成"只有这次能看到"的信息
        return new AdminDtos.ResetPasswordResult(
            target.id(), target.username(), target.displayName(), INITIAL_PASSWORD);
    }

    /**
     * 忽略一条重置申请（输错账号、重复提交、并不是本人）。
     *
     * 单独留一个"忽略"而不是只能靠重置来解决：申请是匿名提交的，
     * 管理员无法先确认身份；如果只有"处理"一条路，遇到明显无效的申请，
     * 唯一的动作就是真的把人家密码重置掉——这比忽略更糟。
     */
    @Transactional
    public void dismissResetRequest(User operator, String userId) {
        if (passwordResets.dismiss(userId, operator.getId()) == 0) {
            throw new BusinessException("RESET_REQUEST_GONE", "这条申请已被处理或不存在", HttpStatus.CONFLICT);
        }
        audit.record(operator, "PASSWORD_RESET_DISMISSED", "重置申请", userId, "SUCCESS", Map.of(
            "detail", "管理员忽略了这条密码重置申请"));
    }

    private static AdminDtos.UserItem toItem(AdminRepository.UserRow row, boolean pendingResetRequest) {
        List<String> roles = row.roleCodes() == null || row.roleCodes().isBlank()
            ? List.of()
            : List.of(row.roleCodes().split(","));
        return new AdminDtos.UserItem(
            row.id(), row.username(), row.displayName(), row.status(), roles,
            roleLabel(roles), row.mustChangePassword(), pendingResetRequest, row.createdAt(), row.testAccount());
    }

    @Transactional
    public AdminDtos.UserItem createTestUser(User operator, AdminDtos.CreateTestUserRequest request) {
        requireAccountAdmin(operator);
        checkTestPassword(request.password());
        if (users.existsByUsername(request.username())) {
            throw new BusinessException("USERNAME_EXISTS", "用户名已存在", HttpStatus.CONFLICT);
        }
        User target = new User(UUID.randomUUID().toString(), request.username(), encoder.encode(request.password()), request.displayName().trim());
        target.setTestAccount(true);
        target.addRole(roles.findById("USER").orElseThrow(() -> new IllegalStateException("基础角色未初始化")));
        try {
            users.saveAndFlush(target);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException("USERNAME_EXISTS", "用户名已存在", HttpStatus.CONFLICT);
        }
        audit.record(operator, "TEST_USER_CREATE", "用户账号", target.getId(), "SUCCESS",
            Map.of("targetName", target.getUsername(), "detail", "管理员创建普通角色测试账号"));
        return toItem(repository.findUserById(target.getId()).orElseThrow(), false);
    }

    @Transactional
    public void setTestPassword(User operator, String userId, AdminDtos.TestPasswordRequest request) {
        requireAccountAdmin(operator);
        checkTestPassword(request.password());
        User target = managedUser(userId);
        if (!target.isTestAccount()) {
            throw new BusinessException("NOT_TEST_ACCOUNT", "仅测试账号允许设置测试密码", HttpStatus.CONFLICT);
        }
        if (repository.setTestPassword(userId, encoder.encode(request.password())) == 0) {
            throw new BusinessException("ACCOUNT_CHANGED", "账号已注销或状态已变化", HttpStatus.CONFLICT);
        }
        passwordResets.resolve(userId, operator.getId());
        audit.record(operator, "TEST_USER_PASSWORD_SET", "用户账号", userId, "SUCCESS",
            Map.of("targetName", target.getUsername(), "detail", "已设置测试密码并使原有会话失效"));
    }

    /** 管理员永久注销账号：无共享引用时清理个人数据；有共享引用时保留历史身份并永久撤销登录，禁止解封。 */
    @Transactional
    public void closeUser(User operator, String userId, AdminDtos.CloseUserRequest request) {
        requireAccountAdmin(operator);
        jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",userId);
        User target = managedUser(userId);
        if (operator.getId().equals(userId)) {
            throw new BusinessException("CLOSE_SELF_BLOCKED", "请到个人资料中注销自己的账号", HttpStatus.CONFLICT);
        }
        if (!target.getUsername().equals(request.confirmedUsername())) {
            throw new BusinessException("CONFIRMATION_MISMATCH", "注销确认的用户名不一致", HttpStatus.BAD_REQUEST);
        }

        if(target.getRoles().stream().anyMatch(r->"ADMIN".equals(r.getCode())))throw new BusinessException("ADMIN_ACCOUNT_PROTECTED","不能在用户管理中注销管理员账号",HttpStatus.CONFLICT);
        if(target.getClosedAt()!=null) return;
        String username = target.getUsername();
        boolean retained=accountDeletion.hasSharedRecords(userId);
        if(retained){
            // Keep foreign-key identities and other people's clinical provenance; revoke login permanently.
            jdbc.update("UPDATE users SET status='DISABLED',closed_at=CURRENT_TIMESTAMP,session_version=session_version+1,password_hash=?,current_profile_id=NULL WHERE id=? AND closed_at IS NULL",encoder.encode(UUID.randomUUID().toString()),userId);
            passwordResets.dismiss(userId,operator.getId());
        }else accountDeletion.deleteAccount(target);

        // 审计在删除之后写：actor 是管理员本人，不受影响；
        // 先写后删的话，删除失败会留下一条"已注销"的假记录
        audit.record(operator, "ADMIN_USER_CLOSE", "用户账号", userId, "SUCCESS",
            Map.of("targetName", username, "detail", retained?"管理员永久注销账号，保留共享来源与历史审核留痕，不允许解封恢复":"管理员删除账号及其个人数据，用户名可再次注册"));
    }
    @Transactional
    public void changeUserStatus(User operator,String userId,AdminDtos.UserStatusRequest request,boolean ban){
        requireAccountAdmin(operator);
        jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE",userId);
        User target=managedUser(userId);
        if(operator.getId().equals(userId) || target.getRoles().stream().anyMatch(r->"ADMIN".equals(r.getCode())))throw new BusinessException("ADMIN_ACCOUNT_PROTECTED","不能封禁或解封管理员账号",HttpStatus.CONFLICT);
        if(!target.getUsername().equals(request.confirmedUsername()))throw new BusinessException("CONFIRMATION_MISMATCH","确认的用户名不一致",HttpStatus.BAD_REQUEST);
        if(request.reason().isBlank() || request.reason().length()>300)throw new BusinessException("INVALID_REASON","请填写300字以内的操作原因",HttpStatus.BAD_REQUEST);
        if(target.getClosedAt()!=null)throw new BusinessException("ACCOUNT_CLOSED","已注销账号不能解封或恢复",HttpStatus.CONFLICT);
        String next=ban?"SUSPENDED":"ACTIVE",expected=ban?"ACTIVE":"SUSPENDED";
        if(next.equals(target.getStatus()))return;
        if(!expected.equals(target.getStatus()))throw new BusinessException("ACCOUNT_CHANGED","账号状态不支持此操作",HttpStatus.CONFLICT);
        if(jdbc.update("UPDATE users SET status=?,session_version=session_version+1 WHERE id=? AND status=? AND closed_at IS NULL",next,userId,expected)!=1)throw new BusinessException("ACCOUNT_CHANGED","账号状态已变化，请刷新",HttpStatus.CONFLICT);
        audit.record(operator,ban?"ADMIN_USER_BAN":"ADMIN_USER_UNBAN","用户账号",userId,"SUCCESS",Map.of("targetName",target.getUsername(),"detail",request.reason().trim()));
    }

    /**
     * 批量清理旧版注销遗留的"已停用"账号。
     *
     * 旧逻辑注销只改状态不删行，用户名被永久占用；这些行现在统一走物理删除。
     * 提示：正常情况下启动清理（ClosedAccountCleanup）已经处理过一次，
     * 这个接口留给"运行期间产生了新的残留"或启动清理被跳过的账号。
     *
     * 刻意不加 @Transactional：每个账号的删除由 AccountDeletionService 单独提交。
     * 若把整批放进一个事务，某个账号因公共数据被拒时会把已删的账号一起回滚，
     * 而且内层事务已标记 rollback-only，外层提交必然失败。
     */
    public AdminDtos.PurgeClosedAccountsResult purgeClosedAccounts(User operator) {
        requireAccountAdmin(operator);
        List<User> targets = users.findClosedAccounts();
        int deleted = 0;
        List<String> skipped = new ArrayList<>();
        for (User target : targets) {
            try {
                accountDeletion.deleteAccount(target);
                deleted++;
            } catch (BusinessException exception) {
                // 经手过公共数据的账号不能强删，保留下来交给管理员处理
                skipped.add(target.getUsername());
            }
        }
        if (deleted > 0) {
            audit.record(operator, "ADMIN_USER_PURGE_CLOSED", "用户账号", "closed-accounts", "SUCCESS",
                Map.of("detail", "批量删除历史注销账号 " + deleted + " 个"
                    + (skipped.isEmpty() ? "" : "，跳过：" + String.join("、", skipped))));
        }
        return new AdminDtos.PurgeClosedAccountsResult(deleted, skipped);
    }

    private User managedUser(String userId) {
        return users.findById(userId).orElseThrow(() -> new BusinessException("USER_NOT_FOUND", "用户不存在", HttpStatus.NOT_FOUND));
    }

    private void requireAccountAdmin(User operator) {
        if (operator == null || operator.getRoles().stream().noneMatch(role -> "ADMIN".equals(role.getCode()))) {
            throw new BusinessException("FORBIDDEN", "仅管理员可管理账号", HttpStatus.FORBIDDEN);
        }
    }

    private void checkTestPassword(String password) {
        if (password == null || password.length() < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException("INVALID_PASSWORD", "密码至少8位且UTF-8编码不超过72字节", HttpStatus.BAD_REQUEST);
        }
    }

    /**
     */
    private static String roleLabel(List<String> roles) {
        return roles.stream()
            .map(code -> ROLE_LABELS.getOrDefault(code, code))
            .sorted((a, b) -> Integer.compare(roleRank(b), roleRank(a)))
            .findFirst()
            .orElse("普通用户");
    }

    private static int roleRank(String label) {
        return switch (label) {
            case "医生" -> 3;
            case "管理员" -> 2;
            default -> 1;
        };
    }

    /* --------------------------------- 审计日志 -------------------------------- */

    @Transactional(readOnly = true)
    public AdminDtos.AuditLogPage auditLogs(String action, String result, String keyword,
                                            int page, int pageSize) {
        String resultFilter = requireEnum(result, AUDIT_RESULTS, "审计结果");
        String actionFilter = blankToNull(action);
        String keywordFilter = blankToNull(keyword);

        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE);

        long total = repository.countAuditLogs(actionFilter, resultFilter, keywordFilter);
        List<AdminDtos.AuditLogItem> items = repository
            .findAuditLogs(actionFilter, resultFilter, keywordFilter, safeSize, (safePage - 1) * safeSize)
            .stream()
            .map(row -> new AdminDtos.AuditLogItem(
                row.id(),
                row.operatorName() == null ? SYSTEM_ACTOR : row.operatorName(),
                row.operatorRole(),
                row.action(),
                row.targetType(),
                row.targetName(),
                row.result(),
                row.detail(),
                row.requestId(),
                row.ip(),
                row.createdAt()))
            .toList();

        return new AdminDtos.AuditLogPage(total, safePage, safeSize, items);
    }

    /** 没绑定机构时给一个明确说法，而不是让"· "后面空着——那看起来像数据坏了 */
    private static String orUnbound(String institutionName) {
        return institutionName == null || institutionName.isBlank() ? "未绑定机构" : institutionName;
    }

    /* ---------------------------------- 辅助 ---------------------------------- */

    private AdminDtos.AlarmItem loadAlarm(String alarmId) {
        AdminRepository.AlarmRow row = repository.findAlarmById(alarmId)
            .orElseThrow(() -> new BusinessException("ALARM_NOT_FOUND", "告警不存在", HttpStatus.NOT_FOUND));
        List<AdminRepository.AlarmActionRow> actions =
            repository.findActionsByAlarmIds(List.of(alarmId)).getOrDefault(alarmId, List.of());
        return toItem(row, actions);
    }

    /** 告警 → 响应结构的唯一实现：列表、详情、处置结果三处共用，避免字段在一处补齐、另一处漏掉 */
    private AdminDtos.AlarmItem toItem(AdminRepository.AlarmRow row,
                                       List<AdminRepository.AlarmActionRow> actions) {
        return new AdminDtos.AlarmItem(
            row.id(),
            row.alarmType(),
            alarmTypeLabel(row.alarmType()),
            row.riskLevel(),
            row.triggerUserName(),
            row.targetProfileName(),
            row.targetMedicineName(),
            summaryText(row.requestSummaryJson()),
            row.status(),
            row.restrictionActive(),
            row.triggeredAt(),
            actions.stream()
                .map(action -> new AdminDtos.AlarmActionView(
                    action.id(),
                    action.action(),
                    action.operatorName() == null ? SYSTEM_ACTOR : action.operatorName(),
                    action.resultNote(),
                    action.createdAt()))
                .toList());
    }

    /** 字典里没有的类型原样下发：宁可让管理员看到裸代码，也不要显示成空白或猜错的文案 */
    private static String alarmTypeLabel(String alarmType) {
        return ALARM_TYPE_LABELS.getOrDefault(alarmType, alarmType);
    }

    /**
     * 过滤参数取值必须在白名单内，传错直接 400。
     *
     * 不校验的话，"筛选条件写错"会被读成"没有这类数据"——空列表最容易被当成事实，
     * 而管理员据此判断"系统没有越权告警"，方向就彻底错了。
     */
    private static String requireEnum(String value, Set<String> allowed, String label) {
        String trimmed = blankToNull(value);
        if (trimmed == null) return null;
        if (!allowed.contains(trimmed)) {
            throw new BusinessException("INVALID_PARAMETER", label + "取值不合法", HttpStatus.BAD_REQUEST);
        }
        return trimmed;
    }

    /**
     * 必填文本校验。
     *
     * 长度上限必须在这里挡：超长会让 INSERT 抛数据库异常 → 接口 500。
     * 管理员看到"系统错误"，而真实原因只是"内容太长"——本可以一句话说清，
     * 也不该被记成服务端故障。
     */
    private static String requireText(String value, String fieldLabel, int maxLength) {
        String trimmed = blankToNull(value);
        if (trimmed == null) {
            throw new BusinessException("INVALID_PARAMETER", "请填写" + fieldLabel, HttpStatus.BAD_REQUEST);
        }
        if (trimmed.length() > maxLength) {
            throw new BusinessException("INVALID_PARAMETER",
                fieldLabel + "不能超过 " + maxLength + " 个字符", HttpStatus.BAD_REQUEST);
        }
        return trimmed;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 把 request_summary 这个自由结构的 JSON 压成一句话。
     *
     * 直接下发原文的话，管理员看到的是 {"summary":"..."} 这样的字符串；
     * 取值顺序固定下来，是为了让同类告警在不同记录里显示成同一种东西——
     * 否则同一个字段一会儿取这个键、一会儿取那个键，读起来像是两种不同的告警。
     */
    private String summaryText(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node.isTextual()) return node.asText();
            for (String key : new String[] { "summary", "message", "detail", "reason" }) {
                JsonNode value = node.get(key);
                if (value != null && value.isTextual()) return value.asText();
            }
            return null;
        } catch (Exception e) {
            // 摘要是历史数据，解析不了就当作没有：不因为一条展示字段让整个告警列表 500
            return null;
        }
    }

    /* ============================== 管理端药品目录 ============================== */

    /** 与 medicines.status 的 CHECK 约束一致 */
    private static final Set<String> MEDICINE_STATUSES = Set.of("DRAFT", "PUBLISHED", "RETIRED");
    /** 与 medicine_categories 的 CHECK 约束一致 */
    private static final Set<String> CATEGORY_STATUSES = Set.of("ACTIVE", "INACTIVE");
    private static final Set<String> CATEGORY_TYPES = Set.of("OTC", "PRESCRIPTION", "SPECIAL", "CONTROLLED");
    /** 与 medicine_interactions 的 CHECK 约束一致 */
    private static final Set<String> INTERACTION_RISKS = Set.of("HIGH", "MEDIUM", "LOW");
    private static final Set<String> INTERACTION_STATUSES = Set.of("ACTIVE", "INACTIVE");
    /** 复核动作与筛选值分开：PENDING 不是可写入的动作 */
    private static final Set<String> REVIEW_ACTIONS = Set.of("REVIEWED", "FLAGGED");
    private static final Set<String> REVIEW_FILTERS = Set.of("PENDING", "REVIEWED", "FLAGGED");
    private static final Set<String> CONVERSATION_STATUSES = Set.of("ACTIVE", "CLOSED");

    @Transactional(readOnly = true)
    public List<AdminDtos.MedicineAdminItem> adminMedicines(String status, String keyword) {
        String statusFilter = requireEnum(status, MEDICINE_STATUSES, "药品状态");
        return repository.findAdminMedicines(statusFilter, blankToNull(keyword)).stream()
            .map(AdminService::toMedicineAdminItem)
            .toList();
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.MedicineAdminItem createMedicine(User operator, AdminDtos.MedicineAdminRequest request) {
        String name = requireText(request.name(), "药品通用名", 160);
        String displayName = requireText(request.displayName(), "药品展示名", 160);
        String categoryId = requireText(request.categoryId(), "药品分类", 36);
        AdminRepository.CategoryRow category = repository.findCategoryById(categoryId)
            .orElseThrow(() -> new BusinessException("CATEGORY_NOT_FOUND", "药品分类不存在", HttpStatus.BAD_REQUEST));
        String status = requireEnum(request.status() == null ? "DRAFT" : request.status(),
            MEDICINE_STATUSES, "药品状态");
        String barcode = normalizeBarcode(request.barcode());
        if (barcode != null) checkBarcode(barcode, null);

        String id = UUID.randomUUID().toString();
        try {
            repository.insertMedicine(id, name, displayName,
                optionalText(request.tradeName(), 160, "商品名"),
                optionalText(request.dosageForm(), 64, "剂型"),
                optionalText(request.manufacturer(), 160, "生产厂家"),
                optionalText(request.approvalNumber(), 64, "批准文号"),
                categoryId, category.activeVersion(),
                barcode, optionalText(request.spec(), 120, "规格"),
                optionalText(request.batchNo(), 64, "批号"),
                optionalText(request.applicablePopulation(), 200, "适用人群"),
                normalizeExpiryDate(request.expiryDate()), status, operator.getId());
        } catch (DataIntegrityViolationException exception) {
            // 先查后写在并发下仍可能撞唯一键；这里把数据库冲突翻译成稳定的业务码
            if (barcode != null) throw barcodeExists();
            throw exception;
        }
        audit.record(operator, "ADMIN_MEDICINE_CREATE", "药品目录", id, "SUCCESS",
            Map.of("targetName", displayName, "detail", "管理员新建药品：" + name));
        return loadMedicine(id);
    }

    /**
     * 编辑药品。状态不走这里：上下架有独立接口并单独记审计，
     * 否则一次"改个错别字"的编辑也会被算成上下架，审计就失去区分能力。
     */
    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.MedicineAdminItem updateMedicine(User operator, String id,
                                                      AdminDtos.MedicineAdminRequest request) {
        AdminRepository.MedicineAdminRow current = repository.findAdminMedicineById(id)
            .orElseThrow(() -> new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND));
        String name = requireText(request.name(), "药品通用名", 160);
        String displayName = requireText(request.displayName(), "药品展示名", 160);
        String categoryId = requireText(request.categoryId(), "药品分类", 36);
        AdminRepository.CategoryRow category = repository.findCategoryById(categoryId)
            .orElseThrow(() -> new BusinessException("CATEGORY_NOT_FOUND", "药品分类不存在", HttpStatus.BAD_REQUEST));
        String barcode = normalizeBarcode(request.barcode());
        if (barcode != null) checkBarcode(barcode, id);

        try {
            if (repository.updateMedicine(id, name, displayName,
                optionalText(request.tradeName(), 160, "商品名"),
                optionalText(request.dosageForm(), 64, "剂型"),
                optionalText(request.manufacturer(), 160, "生产厂家"),
                optionalText(request.approvalNumber(), 64, "批准文号"),
                categoryId, category.activeVersion(),
                barcode, optionalText(request.spec(), 120, "规格"),
                optionalText(request.batchNo(), 64, "批号"),
                optionalText(request.applicablePopulation(), 200, "适用人群"),
                normalizeExpiryDate(request.expiryDate())) == 0) {
                throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND);
            }
        } catch (DataIntegrityViolationException exception) {
            if (barcode != null) throw barcodeExists();
            throw exception;
        }
        audit.record(operator, "ADMIN_MEDICINE_UPDATE", "药品目录", id, "SUCCESS",
            Map.of("targetName", displayName, "detail", "管理员编辑药品：" + current.name() + " → " + name));
        return loadMedicine(id);
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.MedicineAdminItem changeMedicineStatus(User operator, String id,
                                                            AdminDtos.MedicineStatusRequest request) {
        String status = requireEnum(request.status(), MEDICINE_STATUSES, "药品状态");
        AdminRepository.MedicineAdminRow current = repository.findAdminMedicineById(id)
            .orElseThrow(() -> new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND));
        if (status.equals(current.status())) return toMedicineAdminItem(current);
        if (repository.updateMedicineStatus(id, status) == 0) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND);
        }
        audit.record(operator, "ADMIN_MEDICINE_STATUS", "药品目录", id, "SUCCESS",
            Map.of("targetName", current.displayName(),
                "detail", "药品状态：" + current.status() + " → " + status));
        return loadMedicine(id);
    }

    private AdminDtos.MedicineAdminItem loadMedicine(String id) {
        return repository.findAdminMedicineById(id)
            .map(AdminService::toMedicineAdminItem)
            .orElseThrow(() -> new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND));
    }

    private static AdminDtos.MedicineAdminItem toMedicineAdminItem(AdminRepository.MedicineAdminRow row) {
        return new AdminDtos.MedicineAdminItem(
            row.id(), row.name(), row.displayName(), row.tradeName(), row.dosageForm(),
            row.manufacturer(), row.approvalNumber(), row.categoryId(), row.categoryType(), row.categoryName(),
            row.barcode(), row.spec(), row.batchNo(), row.applicablePopulation(), row.expiryDate(),
            row.leafletCount(), row.publishedLeafletCount(), row.status());
    }

    /** 目录有效期是可选资料，但一旦填了就必须是可解析的日期；否则库里的 DATE 列会收到脏字符串。 */
    private static String normalizeExpiryDate(String value) {
        String text = blankToNull(value);
        if (text == null) return null;
        try {
            return LocalDate.parse(text).toString();
        } catch (Exception invalid) {
            throw new BusinessException("INVALID_EXPIRY_DATE", "有效期格式应为 YYYY-MM-DD", HttpStatus.BAD_REQUEST);
        }
    }

    private static String normalizeBarcode(String barcode) {
        return blankToNull(barcode);
    }

    private void checkBarcode(String barcode, String excludeId) {
        if (repository.countMedicinesByBarcode(barcode, excludeId) > 0) throw barcodeExists();
    }

    private static BusinessException barcodeExists() {
        return new BusinessException("BARCODE_EXISTS", "药品条码已存在", HttpStatus.CONFLICT);
    }

    /* ------------------------------ 分类版本维护 ------------------------------ */

    @Transactional(readOnly = true)
    public List<AdminDtos.CategoryItem> medicineCategories() {
        return repository.findCategories().stream().map(AdminService::toCategoryItem).toList();
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.CategoryItem saveCategory(User operator, AdminDtos.CategoryRequest request) {
        String name = requireText(request.name(), "分类名称", 100);
        int version = request.activeVersion();
        if (version < 1) {
            throw new BusinessException("INVALID_PARAMETER", "活跃版本须为正整数", HttpStatus.BAD_REQUEST);
        }
        String status = requireEnum(request.status() == null ? "ACTIVE" : request.status(),
            CATEGORY_STATUSES, "分类状态");
        String categoryType = requireEnum(request.categoryType() == null ? "OTC" : request.categoryType(),
            CATEGORY_TYPES, "分类类型");

        String id = blankToNull(request.id());
        if (id == null) {
            String code = optionalText(request.code(), 64, "分类编码");
            if (code == null) code = "CAT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            String newId = UUID.randomUUID().toString();
            try {
                repository.insertCategory(newId, code, name, categoryType, version, status, operator.getId());
            } catch (DataIntegrityViolationException exception) {
                throw new BusinessException("CATEGORY_CODE_EXISTS", "分类编码已存在", HttpStatus.CONFLICT);
            }
            if (version > 1) insertCategoryVersionIfAbsent(newId, version, operator.getId());
            audit.record(operator, "ADMIN_CATEGORY_CREATE", "药品分类", newId, "SUCCESS",
                Map.of("targetName", name, "detail", "新建分类，活跃版本 v" + version));
            return loadCategory(newId);
        }

        AdminRepository.CategoryRow current = repository.findCategoryById(id)
            .orElseThrow(() -> new BusinessException("CATEGORY_NOT_FOUND", "分类不存在", HttpStatus.NOT_FOUND));
        if (repository.updateCategory(id, name, version, status) == 0) {
            throw new BusinessException("CATEGORY_NOT_FOUND", "分类不存在", HttpStatus.NOT_FOUND);
        }
        if (version != current.activeVersion()) insertCategoryVersionIfAbsent(id, version, operator.getId());
        audit.record(operator, "ADMIN_CATEGORY_UPDATE", "药品分类", id, "SUCCESS",
            Map.of("targetName", name, "detail", "分类活跃版本 v" + current.activeVersion() + " → v" + version));
        return loadCategory(id);
    }

    private void insertCategoryVersionIfAbsent(String categoryId, int version, String operatorId) {
        if (repository.countCategoryVersion(categoryId, version) == 0) {
            repository.insertCategoryVersion(UUID.randomUUID().toString(), categoryId, version, operatorId);
        }
    }

    private AdminDtos.CategoryItem loadCategory(String id) {
        return repository.findCategoryById(id)
            .map(AdminService::toCategoryItem)
            .orElseThrow(() -> new BusinessException("CATEGORY_NOT_FOUND", "分类不存在", HttpStatus.NOT_FOUND));
    }

    private static AdminDtos.CategoryItem toCategoryItem(AdminRepository.CategoryRow row) {
        return new AdminDtos.CategoryItem(row.id(), row.name(), row.code(), row.categoryType(),
            row.activeVersion(), row.status());
    }

    /* ------------------------------ 相互作用维护 ------------------------------ */

    @Transactional(readOnly = true)
    public List<AdminDtos.InteractionItem> interactions() {
        return repository.findInteractions().stream().map(AdminService::toInteractionItem).toList();
    }

    @Transactional
    public AdminDtos.InteractionItem createInteraction(User operator, AdminDtos.InteractionRequest request) {
        String medicineId = requireDrugA(request.drugA());
        String drugB = requireText(request.drugB(), "相互作用药品B", 160);
        String risk = requireEnum(request.risk(), INTERACTION_RISKS, "风险等级");
        String sourceTitle = requireText(request.sourceTitle(), "来源标题", 200);
        String sourceVersion = requireText(request.sourceVersion(), "来源版本", 64);
        String status = requireEnum(request.status() == null ? "ACTIVE" : request.status(),
            INTERACTION_STATUSES, "相互作用状态");
        // 库里 summary/advice 是 NOT NULL；接口允许省略，落库为空串而不是让数据库异常变成 500
        String summary = optionalText(request.summary(), 500, "摘要");
        String advice = optionalText(request.advice(), 500, "建议");
        String id = UUID.randomUUID().toString();
        repository.insertInteraction(id, medicineId, drugB, risk,
            summary == null ? "" : summary, advice == null ? "" : advice,
            sourceTitle, sourceVersion, status);
        audit.record(operator, "ADMIN_INTERACTION_CREATE", "相互作用", id, "SUCCESS",
            Map.of("targetName", drugB, "detail", "新增相互作用：" + risk + "，来源 " + sourceTitle + " " + sourceVersion));
        return loadInteraction(id);
    }

    @Transactional
    public AdminDtos.InteractionItem updateInteraction(User operator, String id,
                                                       AdminDtos.InteractionRequest request) {
        repository.findInteractionById(id)
            .orElseThrow(() -> new BusinessException("INTERACTION_NOT_FOUND", "相互作用不存在", HttpStatus.NOT_FOUND));
        String medicineId = requireDrugA(request.drugA());
        String drugB = requireText(request.drugB(), "相互作用药品B", 160);
        String risk = requireEnum(request.risk(), INTERACTION_RISKS, "风险等级");
        String sourceTitle = requireText(request.sourceTitle(), "来源标题", 200);
        String sourceVersion = requireText(request.sourceVersion(), "来源版本", 64);
        String summary = optionalText(request.summary(), 500, "摘要");
        String advice = optionalText(request.advice(), 500, "建议");
        if (repository.updateInteraction(id, medicineId, drugB, risk,
            summary == null ? "" : summary, advice == null ? "" : advice, sourceTitle, sourceVersion) == 0) {
            throw new BusinessException("INTERACTION_NOT_FOUND", "相互作用不存在", HttpStatus.NOT_FOUND);
        }
        audit.record(operator, "ADMIN_INTERACTION_UPDATE", "相互作用", id, "SUCCESS",
            Map.of("targetName", drugB, "detail", "编辑相互作用：" + sourceTitle + " " + sourceVersion));
        return loadInteraction(id);
    }

    @Transactional
    public AdminDtos.InteractionItem changeInteractionStatus(User operator, String id,
                                                             AdminDtos.InteractionStatusRequest request) {
        String status = requireEnum(request.status(), INTERACTION_STATUSES, "相互作用状态");
        AdminRepository.InteractionAdminRow current = repository.findInteractionById(id)
            .orElseThrow(() -> new BusinessException("INTERACTION_NOT_FOUND", "相互作用不存在", HttpStatus.NOT_FOUND));
        if (repository.updateInteractionStatus(id, status) == 0) {
            throw new BusinessException("INTERACTION_NOT_FOUND", "相互作用不存在", HttpStatus.NOT_FOUND);
        }
        audit.record(operator, "ADMIN_INTERACTION_STATUS", "相互作用", id, "SUCCESS",
            Map.of("targetName", current.drugB(), "detail", "相互作用状态：" + current.status() + " → " + status));
        return loadInteraction(id);
    }

    private String requireDrugA(String drugA) {
        String value = requireText(drugA, "相互作用药品A", 160);
        String medicineId = repository.resolveMedicineId(value);
        if (medicineId == null) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品A不在目录中", HttpStatus.BAD_REQUEST);
        }
        return medicineId;
    }

    private AdminDtos.InteractionItem loadInteraction(String id) {
        return repository.findInteractionById(id)
            .map(AdminService::toInteractionItem)
            .orElseThrow(() -> new BusinessException("INTERACTION_NOT_FOUND", "相互作用不存在", HttpStatus.NOT_FOUND));
    }

    private static AdminDtos.InteractionItem toInteractionItem(AdminRepository.InteractionAdminRow row) {
        return new AdminDtos.InteractionItem(row.id(), row.drugA(), row.drugB(), row.risk(),
            row.summary(), row.advice(), row.sourceTitle(), row.sourceVersion(), row.status());
    }

    /* -------------------------------- 站点公告 -------------------------------- */

    @Transactional(readOnly = true)
    public List<AdminDtos.AnnouncementItem> announcements() {
        return repository.findAnnouncements().stream().map(AdminService::toAnnouncementItem).toList();
    }

    @Transactional
    public AdminDtos.AnnouncementItem publishAnnouncement(User operator, AdminDtos.AnnouncementRequest request) {
        String title = requireText(request.title(), "公告标题", 200);
        String content = requireText(request.content(), "公告内容", 20000);
        String salutation = optionalText(request.salutation(), 200, "称呼");
        String signature = optionalText(request.signature(), 200, "落款署名");
        String signDate = optionalText(request.signDate(), 100, "落款日期");
        String id = UUID.randomUUID().toString();
        repository.insertAnnouncement(id, title, salutation, content, signature, signDate, operator.getId(), request.publishedAt());
        audit.record(operator, "ADMIN_ANNOUNCEMENT_PUBLISH", "站点公告", id, "SUCCESS",
            Map.of("targetName", title, "detail", request.publishedAt()==null ? "管理员发布公告" : "定时生效 " + request.publishedAt()));
        return loadAnnouncement(id);
    }

    /** 编辑并重新发布：更新原公告的正文与落款，重新置为 PUBLISHED 并刷新发布时间，替换旧的已发布版本。 */
    @Transactional
    public AdminDtos.AnnouncementItem updateAnnouncement(User operator, String id, AdminDtos.AnnouncementRequest request) {
        repository.findAnnouncementById(id)
            .orElseThrow(() -> new BusinessException("ANNOUNCEMENT_NOT_FOUND", "公告不存在", HttpStatus.NOT_FOUND));
        String title = requireText(request.title(), "公告标题", 200);
        String content = requireText(request.content(), "公告内容", 20000);
        String salutation = optionalText(request.salutation(), 200, "称呼");
        String signature = optionalText(request.signature(), 200, "落款署名");
        String signDate = optionalText(request.signDate(), 100, "落款日期");
        if (repository.updateAnnouncement(id, title, salutation, content, signature, signDate, operator.getId(), request.publishedAt()) == 0) {
            throw new BusinessException("ANNOUNCEMENT_NOT_FOUND", "公告不存在", HttpStatus.NOT_FOUND);
        }
        audit.record(operator, "ADMIN_ANNOUNCEMENT_UPDATE", "站点公告", id, "SUCCESS",
            Map.of("targetName", title, "detail", "管理员修改并重新发布公告"));
        return loadAnnouncement(id);
    }

    @Transactional(readOnly = true)
    public AdminDtos.AnnouncementItem announcement(String id) {
        return loadAnnouncement(id);
    }

    @Transactional
    public AdminDtos.AnnouncementItem offlineAnnouncement(User operator, String id) {
        AdminRepository.AnnouncementRow current = repository.findAnnouncementById(id)
            .orElseThrow(() -> new BusinessException("ANNOUNCEMENT_NOT_FOUND", "公告不存在", HttpStatus.NOT_FOUND));
        if ("OFFLINE".equals(current.status())) return toAnnouncementItem(current);
        if (repository.offlineAnnouncement(id) == 0) {
            throw new BusinessException("ANNOUNCEMENT_NOT_FOUND", "公告不存在", HttpStatus.NOT_FOUND);
        }
        audit.record(operator, "ADMIN_ANNOUNCEMENT_OFFLINE", "站点公告", id, "SUCCESS",
            Map.of("targetName", current.title(), "detail", "管理员下架公告"));
        return loadAnnouncement(id);
    }

    private AdminDtos.AnnouncementItem loadAnnouncement(String id) {
        return repository.findAnnouncementById(id)
            .map(AdminService::toAnnouncementItem)
            .orElseThrow(() -> new BusinessException("ANNOUNCEMENT_NOT_FOUND", "公告不存在", HttpStatus.NOT_FOUND));
    }

    private static AdminDtos.AnnouncementItem toAnnouncementItem(AdminRepository.AnnouncementRow row) {
        return new AdminDtos.AnnouncementItem(row.id(), row.title(), row.content(),
            row.salutation(), row.signature(), row.signDate(), row.status(),
            row.publishedBy(), row.publishedAt(), row.createdAt(), row.updatedAt());
    }

    /* ------------------------------ 提醒投递台账 ------------------------------ */

    /**
     * 只读分页查询提醒投递记录，含模拟短信箱（channel=SMS_DEMO）。
     *
     * 不写审计日志：这是管理员日常排查送达的查看动作，与审计日志查询同类；
     * 写操作（如公告发布、账号处置）才逐条留痕，避免查看行为把审计表淹没。
     */
    @Transactional(readOnly = true)
    public AdminDtos.DeliveryPage reminderDeliveries(String channel, String status, String keyword,
                                                     int page, int pageSize) {
        String channelFilter = requireEnum(channel, DELIVERY_CHANNELS, "通知渠道");
        String statusFilter = requireEnum(status, DELIVERY_STATUSES, "投递状态");
        String keywordFilter = blankToNull(keyword);

        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE);

        long total = repository.countDeliveries(channelFilter, statusFilter, keywordFilter);
        List<AdminDtos.DeliveryItem> items = repository
            .findDeliveries(channelFilter, statusFilter, keywordFilter, safeSize, (safePage - 1) * safeSize)
            .stream()
            .map(row -> new AdminDtos.DeliveryItem(
                row.id(), row.channel(), row.status(), row.attempts(), row.note(),
                row.recipientName(), row.createdAt(), row.updatedAt()))
            .toList();
        return new AdminDtos.DeliveryPage(total, safePage, safeSize, items);
    }

    /* ------------------------------ 问答审核 ------------------------------ */

    @Transactional(readOnly = true)
    public AdminDtos.AiConversationPage aiConversations(String status, String userId, int page, int pageSize) {
        String reviewFilter = null;
        String conversationFilter = null;
        String statusFilter = blankToNull(status);
        if (statusFilter != null) {
            if (REVIEW_FILTERS.contains(statusFilter)) reviewFilter = statusFilter;
            else if (CONVERSATION_STATUSES.contains(statusFilter)) conversationFilter = statusFilter;
            else throw new BusinessException("INVALID_PARAMETER", "问答状态取值不合法", HttpStatus.BAD_REQUEST);
        }
        String userFilter = blankToNull(userId);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, pageSize), MAX_PAGE_SIZE);

        long total = repository.countAiConversations(reviewFilter, conversationFilter, userFilter);
        List<AdminDtos.AiConversationItem> items = repository
            .findAiConversations(reviewFilter, conversationFilter, userFilter, safeSize, (safePage - 1) * safeSize)
            .stream().map(AdminService::toAiConversationItem).toList();
        return new AdminDtos.AiConversationPage(total, safePage, safeSize, items);
    }

    @Transactional(readOnly = true)
    public List<AdminDtos.AiMessageItem> aiMessages(String conversationId) {
        repository.findAiConversationById(conversationId)
            .orElseThrow(() -> new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND));
        return repository.findAiMessages(conversationId).stream()
            .map(row -> new AdminDtos.AiMessageItem(row.id(), row.role(), row.content(),
                row.refusalReason(), row.imageId(), row.createdAt()))
            .toList();
    }

    @Transactional
    public AdminDtos.AiConversationItem reviewAiConversation(User operator, String id,
                                                             AdminDtos.AiConversationReviewRequest request) {
        String status = requireEnum(request.status(), REVIEW_ACTIONS, "复核状态");
        String note = blankToNull(request.note());
        if (note != null && note.length() > 500) {
            throw new BusinessException("INVALID_PARAMETER", "复核备注不能超过 500 个字符", HttpStatus.BAD_REQUEST);
        }
        repository.findAiConversationById(id)
            .orElseThrow(() -> new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND));
        if (repository.updateAiReview(id, status, operator.getId(), note) == 0) {
            throw new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND);
        }
        // 审计只记动作与管理员自己的备注，不记问答正文——正文属于用户隐私
        audit.record(operator, "ADMIN_AI_REVIEW", "AI问答", id, "SUCCESS",
            Map.of("detail", "复核状态：" + status + (note == null ? "" : "，备注：" + note)));
        return loadAiConversation(id);
    }

    @Transactional
    public void deleteAiConversation(User operator, String id) {
        repository.findAiConversationById(id)
            .orElseThrow(() -> new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND));
        if (repository.deleteAiConversationCascade(id) == 0) {
            throw new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND);
        }
        // 审计在级联删除之后写：actor 是管理员本人，不会被删掉；正文不进审计
        audit.record(operator, "ADMIN_AI_CONVERSATION_DELETE", "AI问答", id, "SUCCESS",
            Map.of("detail", "管理员删除问答及其消息、图片与不再被引用的来源"));
    }

    private AdminDtos.AiConversationItem loadAiConversation(String id) {
        return repository.findAiConversationById(id)
            .map(AdminService::toAiConversationItem)
            .orElseThrow(() -> new BusinessException("CONVERSATION_NOT_FOUND", "问答不存在", HttpStatus.NOT_FOUND));
    }

    private static AdminDtos.AiConversationItem toAiConversationItem(AdminRepository.AiConversationRow row) {
        return new AdminDtos.AiConversationItem(row.id(), row.userId(), row.userName(), row.profileId(),
            row.profileName(), row.title(), row.status(), row.reviewStatus(), row.reviewedBy(),
            row.reviewedAt(), row.reviewNote(), row.createdAt(), row.messageCount(), row.lastUserQuestion());
    }

    /* ------------------------------ 新增辅助 ------------------------------ */

    /** 可选文本：空白视为未提供，超长直接 400，避免把参数错误伪装成数据库故障。 */
    private static String optionalText(String value, int maxLength, String fieldLabel) {
        String trimmed = blankToNull(value);
        if (trimmed != null && trimmed.length() > maxLength) {
            throw new BusinessException("INVALID_PARAMETER",
                fieldLabel + "不能超过 " + maxLength + " 个字符", HttpStatus.BAD_REQUEST);
        }
        return trimmed;
    }

    private void requireLeafletMedicine(String id) {
        if (!repository.hasMedicine(id)) {
            throw new BusinessException("MEDICINE_NOT_FOUND", "药品不存在", HttpStatus.NOT_FOUND);
        }
    }

    private AdminDtos.LeafletView leaflet(String id, boolean lock) {
        return repository.leaflet(id, lock).orElseThrow(() ->
            new BusinessException("LEAFLET_NOT_FOUND", "说明书不存在", HttpStatus.NOT_FOUND));
    }

    public List<AdminDtos.LeafletView> leaflets(String medicineId) {
        requireLeafletMedicine(medicineId);
        return repository.leaflets(medicineId);
    }

    private AdminDtos.LeafletRequest checkedLeaflet(AdminDtos.LeafletRequest request) {
        String title = requireText(request.title(), "标题或来源", 200);
        String version = requireText(request.versionLabel(), "版本号", 64);
        String content = optionalLeafletSection(request.content(), "说明书正文");
        String ingredients = optionalLeafletSection(request.ingredients(), "成分");
        String indications = optionalLeafletSection(request.indications(), "适应症或功能主治");
        String dosage = optionalLeafletSection(request.dosage(), "用法用量");
        String contraindications = optionalLeafletSection(request.contraindications(), "禁忌");
        String adverseReactions = optionalLeafletSection(request.adverseReactions(), "不良反应");
        String precautions = optionalLeafletSection(request.precautions(), "注意事项");
        String specialPopulations = optionalLeafletSection(request.specialPopulations(), "特殊人群相关说明");
        String interactions = optionalLeafletSection(request.interactions(), "药物相互作用");
        if (content == null && ingredients == null && indications == null && dosage == null
            && contraindications == null && adverseReactions == null && precautions == null
            && specialPopulations == null && interactions == null) {
            throw new BusinessException("LEAFLET_EMPTY", "请至少填写一项说明书内容", HttpStatus.BAD_REQUEST);
        }
        return new AdminDtos.LeafletRequest(title, version, content, ingredients, indications, dosage,
            contraindications, adverseReactions, precautions, specialPopulations, interactions);
    }

    /** 说明书分段文本：空白视为未提供，非空时限字符数与 UTF-8 字节数，避免撑破 TEXT 列。 */
    private static String optionalLeafletSection(String value, String fieldLabel) {
        String trimmed = blankToNull(value);
        if (trimmed == null) return null;
        if (trimmed.length() > 65535 || trimmed.getBytes(StandardCharsets.UTF_8).length > 65535) {
            throw new BusinessException("LEAFLET_TOO_LONG", fieldLabel + "超过 65535 字节", HttpStatus.BAD_REQUEST);
        }
        return trimmed;
    }

    private BusinessException duplicateVersion() {
        return new BusinessException("LEAFLET_VERSION_CONFLICT", "该药品已有相同版本号的说明书", HttpStatus.CONFLICT);
    }

    private AdminDtos.LeafletView logLeaflet(User operator, String id, String action) {
        var row = leaflet(id, false);
        audit.record(operator, action, "药品说明书", id, "SUCCESS",
            Map.of("targetName", row.title(), "medicineId", row.medicineId(),
                "detail", row.versionLabel() + " · " + row.status()));
        return row;
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.LeafletView createLeaflet(User operator, String medicineId, AdminDtos.LeafletRequest request) {
        requireLeafletMedicine(medicineId);
        String id = UUID.randomUUID().toString();
        try {
            repository.insertLeaflet(id, medicineId, checkedLeaflet(request));
        } catch (DuplicateKeyException ex) {
            throw duplicateVersion();
        }
        return logLeaflet(operator, id, "ADMIN_LEAFLET_CREATE");
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.LeafletView updateLeaflet(User operator, String id, AdminDtos.LeafletRequest request) {
        var current = leaflet(id, true);
        try {
            repository.updateLeaflet(id, checkedLeaflet(request));
        } catch (DuplicateKeyException ex) {
            throw duplicateVersion();
        }
        if ("PUBLISHED".equals(current.status())) {
            repository.setLeafletStatus(id, current.status(), operator.getId());
        }
        return logLeaflet(operator, id, "ADMIN_LEAFLET_UPDATE");
    }

    @Transactional
    @CacheEvict(cacheNames = "medicineCatalog", allEntries = true)
    public AdminDtos.LeafletView setLeafletStatus(User operator, String id, String status) {
        var current = leaflet(id, true);
        if (status.equals(current.status())) return current;
        if ("PUBLISHED".equals(status)) {
            checkedLeaflet(new AdminDtos.LeafletRequest(
                current.title(), current.versionLabel(), current.content(),
                current.ingredients(), current.indications(), current.dosage(),
                current.contraindications(), current.adverseReactions(), current.precautions(),
                current.specialPopulations(), current.interactions()));
        }
        repository.setLeafletStatus(id, status, operator.getId());
        return logLeaflet(operator, id, "ADMIN_LEAFLET_STATUS");
    }
}
