package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.AdminRepository;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.RoleRepository;
import org.springframework.dao.DataIntegrityViolationException;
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
 * 管理后台的业务逻辑：安全告警、医疗机构、审计日志。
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

    /** 与 medical_institutions 的列宽保持一致，超长在这里挡下而不是让数据库抛异常 */
    private static final int INSTITUTION_NAME_MAX = 160;
    private static final int INSTITUTION_CODE_MAX = 64;

    /** 审计日志单页上限。审计表只增不减，不设上限的 pageSize 早晚会把服务打满 */
    private static final int MAX_PAGE_SIZE = 100;

    /** 发起人已不存在（账号被删）或本就没有发起人（系统动作）时的展示名 */
    private static final String SYSTEM_ACTOR = "系统";

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final AdminRepository repository;
    private final AuditService audit;
    private final ObjectMapper objectMapper;
    /** 证明复核通过要生成正式提醒。排期与任务展开复用提醒模块的实现，不在这里再写一份 */
    private final ReminderRepository reminders;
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
                        ReminderRepository reminders, PasswordEncoder encoder,
                        PasswordResetService passwordResets, UserRepository users, RoleRepository roles,
                        AccountDeletionService accountDeletion, NotificationService notifications) {
        this.jdbc=jdbc;
        this.repository = repository;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.reminders = reminders;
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

    /* --------------------------------- 医疗机构 -------------------------------- */

    /**
     * 机构列表。
     *
     * 排序保持"按创建先后"，与演示实现一致：管理页的搜索框是在客户端过滤的，
     * 顺序一改不会报错，只会让人以为自己之前看的那条不见了。
     */
    @Transactional(readOnly = true)
    public List<AdminDtos.InstitutionItem> institutions() {
        return repository.findInstitutions().stream().map(AdminService::toItem).toList();
    }

    /** 新建医疗机构。 */
    @Transactional
    public AdminDtos.InstitutionItem createInstitution(User operator, String name, String institutionCode, String institutionType) {
        String safeName = requireText(name, "机构名称", INSTITUTION_NAME_MAX);
        String safeCode = requireText(institutionCode, "机构编码", INSTITUTION_CODE_MAX);

        // 先查重再插入。库里 institution_code 有 UNIQUE 约束，靠它兜底当然拦得住重复，
        // 但那样抛出来的是数据库异常 → 接口 500，管理员看到的是"系统错误"；
        // 而真实原因只是"这个编码已经被用过"，本可以一句话说清。
        if (repository.existsInstitutionCode(safeCode)) {
            throw new BusinessException("INSTITUTION_CODE_EXISTS", "机构编码已存在", HttpStatus.CONFLICT);
        }

        String id = UUID.randomUUID().toString();
        repository.insertInstitution(id, safeName, safeCode, operator.getId());
        repository.setInstitutionType(id, institutionType == null ? (safeName.contains("诊所") ? "CLINIC" : "HOSPITAL") : institutionType);

        // 创建机构会影响之后所有医生的资质绑定对象，处在权限边界上，必须留痕
        audit.record(operator, "INSTITUTION_CREATE", "医疗机构", id, "SUCCESS", Map.of(
            "targetName", safeName,
            "detail", "机构编码 " + safeCode + "，状态启用"));

        return repository.findInstitutionById(id)
            .map(AdminService::toItem)
            // 同一事务里刚写入却读不回来，说明写入没生效——这种不一致必须暴露，
            // 不能靠"回填一个看起来对的响应"掩盖过去
            .orElseThrow(() -> new IllegalStateException("机构写入后读回失败 id=" + id));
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

    /* ------------------------------- 医生资质审核 ------------------------------- */

    /** 前端只发这三个状态，作为筛选白名单 */
    private static final Set<String> DOCTOR_REVIEW_STATUSES = Set.of("PENDING", "APPROVED", "REJECTED");

    /** 与 doctor_credential_reviews.comment 的列宽一致，超长在这里挡下而不是让数据库抛异常 */
    private static final int REVIEW_COMMENT_MAX = 500;

    /** 通过时设置的资质有效期，与页面文案「审核通过后设置资质有效期」及 README 的 1 年一致 */
    private static final int CREDENTIAL_VALID_DAYS = 365;

    @Transactional(readOnly = true)
    public List<AdminDtos.DoctorReviewItem> doctorReviews(String status) {
        String filter = requireEnum(status, DOCTOR_REVIEW_STATUSES, "审核状态");
        return repository.findDoctorReviews(filter).stream().map(AdminService::toItem).toList();
    }

    /**
     * 审批医生资质。
     *
     * 资质状态、机构绑定、审批流水、审计写在同一个事务里。
     * 它们是同一次审批的四个侧面：分开提交就会出现"资质已通过、机构绑定还挂着待审"这类中间态，
     * 而下游判断医生能否开具正式医嘱时，依据分散在两处就会给出相反的结论。
     */
    @Transactional
    public AdminDtos.DoctorReviewItem reviewDoctor(User reviewer, String doctorId, boolean approved, String comment) {
        AdminRepository.DoctorReviewRow current = repository.findDoctorReviewById(doctorId)
            .orElseThrow(() -> new BusinessException("DOCTOR_NOT_FOUND", "资质申请不存在", HttpStatus.NOT_FOUND));

        // 仅 PENDING 可审：已通过/已驳回再点一次若静默覆盖，"谁在什么时候定的"就被最后一次点击抹掉了
        if (!"PENDING".equals(current.status())) {
            throw new BusinessException("DOCTOR_REVIEW_ALREADY_HANDLED", "该申请已处理", HttpStatus.CONFLICT);
        }

        String note = blankToNull(comment);
        if (note != null && note.length() > REVIEW_COMMENT_MAX) {
            throw new BusinessException("INVALID_PARAMETER",
                "审批意见不能超过 " + REVIEW_COMMENT_MAX + " 个字符", HttpStatus.BAD_REQUEST);
        }
        // 驳回必须写理由：被驳回的医生能看到的就是这句话，没有它只能反复重提
        if (!approved && note == null) {
            throw new BusinessException("INVALID_PARAMETER",
                "驳回时请填写理由，申请人是靠它知道下一步怎么改", HttpStatus.BAD_REQUEST);
        }

        String validFrom = approved ? LocalDate.now().toString() : null;
        String validTo = approved ? LocalDate.now().plusDays(CREDENTIAL_VALID_DAYS).toString() : null;

        int updated = repository.updateDoctorApproval(doctorId, current.version(),
            approved ? "APPROVED" : "REJECTED", validFrom, validTo);
        if (updated == 0) {
            throw new BusinessException("DOCTOR_CONCURRENT_MODIFIED",
                "该申请刚被其他人处理过，请刷新后重试", HttpStatus.CONFLICT);
        }
        repository.insertDoctorReview(doctorId, reviewer.getId(), approved ? "APPROVED" : "REJECTED", note);
        /*
         * 机构绑定只在通过时同步。
         *
         * 驳回针对的是申请人这份资质材料，机构本身没有"被驳回"这回事：
         * 把绑定写成 REJECTED，资质页就会把在册机构标成"已驳回"，
         * 看起来像医院出了问题，而不是这个人的资料没填全。
         * 驳回后绑定保持 PENDING，等申请人改完资料重新提交时一并审核。
         */
        if (approved) {
            repository.approvePrimaryBinding(doctorId, reviewer.getId(), validFrom, validTo);
        }
        /*
         * 通过审核才把身份写进账号角色。
         *
         * 只把 doctor_profiles 置为 APPROVED 是不够的：所有权限判断（能否创建医嘱、
         * 能否审核医嘱、前端路由守卫）看的都是账号的 roles。少这一步，用户会看到
         * "已通过审核"，却仍然什么都不能做——而管理员这边还显示审批成功。
         *
         * 只加不删：被驳回时本来就没有授予过。已有角色属于历史授权，
         * 不在这次申请的处置范围内。
         */
        if (approved) grantDoctorRole(current.userId(), current.applyRole());

        /*
         * 结果写进站内消息。
         * 被驳回的人尤其需要这一条：页面上只剩一个 REJECTED 标签，
         * 而"下一步怎么改"全在审批意见里，没有消息就只能靠反复点开申请页去翻。
         *
         * 落点按结论分开：驳回后要做的是改资料重新提交，直接落到申请页；
         * 通过后没有可改的东西，落到资质详情页看有效期与机构绑定。
         * 两条都指同一个页面，会让其中一种人先看到一张与自己无关的表单。
         */
        notifications.notify(current.userId(), "DOCTOR_REVIEW",
            approved ? "医生资质审核通过" : "医生资质审核未通过",
            approved
                ? "你已成为" + ROLE_LABELS.getOrDefault(current.applyRole(), "医生")
                    + "，资质有效期至 " + validTo + "。"
                : "驳回理由：" + note,
            approved ? "/doctor/profile" : "/doctor/apply");

        /*
         * 审计结果只写 SUCCESS。
         * audit_logs 的 CHECK 只允许 SUCCESS/DENIED/FAILED，而"驳回"是业务决定、不是操作失败：
         * 把它塞进 result 会直接撞约束（整个事务回滚），塞进 detail 才既留住信息又不改写审计语义。
         * 代价是审计页那个「已驳回」筛选项查不到记录——这一点已在交付说明里标注。
         */
        audit.record(reviewer, approved ? "DOCTOR_REVIEW_APPROVE" : "DOCTOR_REVIEW_REJECT",
            "医生资质", doctorId, "SUCCESS", Map.of(
                "targetName", current.applicantName() + " · " + orUnbound(current.institutionName()),
                "detail", note != null ? note : (approved ? "同意资质申请" : "驳回资质申请")));

        return repository.findDoctorReviewById(doctorId).map(AdminService::toItem)
            // 同一事务里刚写入却读不回来，说明写入没生效。这种不一致必须暴露，
            // 不能回填一个"看起来对"的响应掩盖过去
            .orElseThrow(() -> new IllegalStateException("资质审批后读回失败 id=" + doctorId));
    }

    /**
     * 把审核通过的身份写进账号角色。
     *
     * 历史数据里没有 applied_role 时默认就是 DOCTOR，这里保持同一口径。
     */
    private void grantDoctorRole(String userId, String applyRole) {
        String code = "DOCTOR";
        // 找不到账号或角色定义都说明数据不完整：这时候让审批失败并回滚，
        // 比"审批成功但权限没给"要好——后者要等到用户点开医嘱页才会发现
        User user = users.findById(userId)
            .orElseThrow(() -> new IllegalStateException("资质审批找不到申请人账号 userId=" + userId));
        boolean held = user.getRoles().stream().anyMatch(role -> code.equals(role.getCode()));
        if (held) return;
        Role role = roles.findById(code)
            .orElseThrow(() -> new IllegalStateException("缺少角色定义 code=" + code));
        user.addRole(role);
        users.save(user);
    }

    private static AdminDtos.DoctorReviewItem toItem(AdminRepository.DoctorReviewRow row) {
        return new AdminDtos.DoctorReviewItem(
            row.id(), row.applicantName(), row.institutionName(), row.department(), row.title(),
            row.credentialNumber(), row.credentialNumberMasked(), row.applyRole(), row.status(),
            row.submittedAt(), row.comment(),
            row.reviewedAt(), row.validFrom(), row.validTo());
    }

    /** 没绑定机构时给一个明确说法，而不是让"· "后面空着——那看起来像数据坏了 */
    private static String orUnbound(String institutionName) {
        return institutionName == null || institutionName.isBlank() ? "未绑定机构" : institutionName;
    }

    /* ----------------------------- 特殊药品证明复核 ----------------------------- */

    /** 与 special_medicine_requests.status 的 CHECK 一致；前端只发前三个（EXPIRED 由系统过期） */
    private static final Set<String> SPECIAL_REQUEST_STATUSES = Set.of("PENDING", "APPROVED", "REJECTED");

    @Transactional(readOnly = true)
    public List<AdminDtos.SpecialRequestItem> specialRequests(String status) {
        String filter = requireEnum(status, SPECIAL_REQUEST_STATUSES, "复核状态");
        return repository.findSpecialRequests(filter).stream().map(AdminService::toItem).toList();
    }

    private static AdminDtos.SpecialRequestItem toItem(AdminRepository.SpecialRequestRow row) {
        return new AdminDtos.SpecialRequestItem(
            row.id(), row.profileId(), row.profileName(), row.applicantName(), row.prescriptionId(),
            row.medicineName(), row.proofFileKey(), row.proofFileHash(), row.statedInstitutionName(),
            row.statedDoctorName(), row.statedEffectiveTo(), row.status(), row.reviewerName(),
            row.reviewComment(), row.reviewedAt(), row.createdAt());
    }

    /* -------------------------- 特殊药品证明复核（写） -------------------------- */

    private static final Set<String> REVIEW_DECISIONS = Set.of("APPROVED", "REJECTED");

    /** 处方没有设定疗程时的生成窗口，与 OTC 链路取同一口径 */
    private static final int LONG_TERM_WINDOW_DAYS = 180;

    /** 生成任务的天数上限：一份异常处方不该把任务表撑爆 */
    private static final int MAX_GENERATED_DAYS = 365;

    /**
     * 复核特殊药品证明。
     *
     * 申请状态、处方状态、正式提醒、审计写在同一个事务里：复核通过的全部意义就是
     * "从这一刻起可以照此服药"，其中任何一步单独成立，得到的都是一个自相矛盾的系统。
     */
    @Transactional
    public AdminDtos.SpecialRequestItem reviewSpecialRequest(User reviewer, String requestId,
                                                             String decision, String comment) {
        // 未选决定要显式拒绝：否则会被当成"不是 APPROVED"而走成驳回，
        // 报出来的错误还是"请填写理由"——提示指向的地方完全不对
        if (blankToNull(decision) == null) {
            throw new BusinessException("INVALID_PARAMETER", "请选择复核决定（APPROVED / REJECTED）",
                HttpStatus.BAD_REQUEST);
        }
        String code = requireEnum(decision, REVIEW_DECISIONS, "复核决定");
        AdminRepository.SpecialRequestDetail detail = repository.findSpecialRequestDetail(requestId)
            .orElseThrow(() -> new BusinessException("SPECIAL_REQUEST_NOT_FOUND", "证明申请不存在",
                HttpStatus.NOT_FOUND));

        if (!"PENDING".equals(detail.status())) {
            throw new BusinessException("SPECIAL_REQUEST_ALREADY_REVIEWED", "该申请已复核", HttpStatus.CONFLICT);
        }
        String note = blankToNull(comment);
        if (note != null && note.length() > REVIEW_COMMENT_MAX) {
            throw new BusinessException("INVALID_PARAMETER",
                "复核意见不能超过 " + REVIEW_COMMENT_MAX + " 个字符", HttpStatus.BAD_REQUEST);
        }
        boolean approved = "APPROVED".equals(code);
        if (!approved && note == null) {
            throw new BusinessException("INVALID_PARAMETER",
                "驳回时请填写理由，申请人是靠它知道下一步怎么改", HttpStatus.BAD_REQUEST);
        }

        /*
         * 通过前的两项前置校验。页面文案写着「复核前需校验医嘱是否存在且有效」，
         * 而 mock 一句都没做——但"复核"若不校验这句话，它就只是转发。
         */
        if (approved) {
            if (detail.versionId() == null || detail.medicineId() == null) {
                throw new BusinessException("PRESCRIPTION_VERSION_MISSING",
                    "该申请关联的医嘱还没有生效版本，无法生成提醒", HttpStatus.CONFLICT);
            }
            if (!"PENDING_EFFECTIVE".equals(detail.prescriptionStatus())
                && !"APPROVED".equals(detail.prescriptionStatus())) {
                throw new BusinessException("PRESCRIPTION_NOT_EFFECTIVE",
                    "关联医嘱当前状态不允许生成提醒（需为待生效或已通过）", HttpStatus.CONFLICT);
            }
        }

        if (repository.updateSpecialRequestReview(requestId, detail.status(), code, reviewer.getId(), note) == 0) {
            throw new BusinessException("SPECIAL_REQUEST_CONCURRENT_MODIFIED",
                "该申请刚被其他人复核过，请刷新后重试", HttpStatus.CONFLICT);
        }

        if (approved) {
            // 处方激活失败说明它已经不是待生效状态（被停用或过期），此时不应继续生成提醒
            if (repository.activatePrescription(detail.prescriptionId()) == 0) {
                throw new BusinessException("PRESCRIPTION_NOT_EFFECTIVE",
                    "关联医嘱已不是待生效状态，已中止生成提醒", HttpStatus.CONFLICT);
            }
            generatePlan(reviewer, detail);
        }

        AdminRepository.SpecialRequestRow row = repository.findSpecialRequestById(requestId)
            .orElseThrow(() -> new IllegalStateException("复核后读回失败 id=" + requestId));

        /*
         * 复核结果写进站内消息：申请人不会一直盯着这一页，
         * 而"通过了没有"决定他能不能按这份医嘱吃药，必须有一个能回看的地方。
         */
        notifications.notify(detail.applicantId(), "SPECIAL_PROOF",
            approved ? "特殊药品证明复核通过" : "特殊药品证明复核未通过",
            approved
                ? "「" + orUnbound(row.medicineName()) + "」的证明已通过复核，正式提醒已生成。"
                : "驳回理由：" + note,
            "/prescriptions");

        // 审计结果只写 SUCCESS（与资质审批同理）：驳回是业务决定而非操作失败，
        // 写进 detail 才能既留住信息、又不撞 audit_logs 的 CHECK 约束
        audit.record(reviewer, "SPECIAL_PROOF_REVIEW", "特殊药品证明", requestId, "SUCCESS", Map.of(
            "targetName", orUnbound(row.medicineName()) + " · " + orUnbound(row.profileName()),
            "detail", note != null ? note : "证明索引与医嘱一致，同意并生成正式提醒"));

        return toItem(row);
    }

    /**
     * 生成正式提醒计划与任务。
     *
     * 排期规则**直接沿用处方版本的 schedule_rule**，在这里不另立一套解析与展开：
     * 同一份处方经"OTC"和"证明复核"两条路进来，若各有一套排期，
     * 表现就是"同一个药、提醒时间不一样"，而两边单独看都很正常。
     */
    private void generatePlan(User reviewer, AdminRepository.SpecialRequestDetail detail) {
        List<String> times = new ArrayList<>();
        int intervalDays = 1;
        int durationDays = detail.durationDays() == null ? 0 : detail.durationDays();
        try {
            JsonNode rule = objectMapper.readTree(detail.scheduleRule());
            rule.path("times").forEach(node -> times.add(node.asText()));
            intervalDays = Math.max(1, rule.path("intervalDays").asInt(1));
            if (durationDays <= 0) durationDays = rule.path("durationDays").asInt(0);
        } catch (Exception e) {
            // 排期规则是处方版本的一部分，解析不了就无法排期。宁可中止复核，
            // 也不要生成一张"时间点靠猜"的提醒表——用户会照着它吃药
            throw new BusinessException("SCHEDULE_RULE_INVALID",
                "处方版本的排期规则无法解析，已中止生成提醒", HttpStatus.CONFLICT);
        }
        if (times.isEmpty()) {
            throw new BusinessException("SCHEDULE_RULE_INVALID",
                "处方版本没有服药时间点，无法生成提醒", HttpStatus.CONFLICT);
        }
        times.sort(String::compareTo);

        LocalDate start = LocalDate.now();
        int span = durationDays > 0 ? Math.min(durationDays, MAX_GENERATED_DAYS) : LONG_TERM_WINDOW_DAYS;
        LocalDate end = start.plusDays(span - 1L);

        // 重复用药检测必须在写入自己之前做，否则查到的"冲突"就是刚写进去的这条计划
        ReminderRepository.PlanSpan conflict =
            reminders.findConflictingPlan(detail.profileId(), detail.medicineId(), start, end);
        if (conflict != null) {
            repository.insertDuplicatePlanAlarm(detail.profileId(), detail.medicineId(),
                "同一药品存在重复用药计划：与 " + conflict.startDate() + " 起的计划重叠");
        }

        String planId = UUID.randomUUID().toString();
        reminders.insertSpecialProofPlan(planId, detail.profileId(), detail.medicineId(), reviewer.getId(),
            detail.versionId(), detail.id(), detail.dosageText(), detail.frequencyText(),
            detail.scheduleRule(), start, end);

        LocalDateTime now = LocalDateTime.now();
        String role = actorRole(reviewer);
        // 与 OTC 链路完全同一套展开方式：已过点的时刻记为 SKIPPED 并追加事实记录，
        // 不记成待办——否则用户一进来就看到一条永远补不上的欠账，还会被计入待服次数
        for (int offset = 0; offset < span; offset += intervalDays) {
            LocalDate date = start.plusDays(offset);
            for (String time : times) {
                LocalDateTime at = LocalDateTime.of(date, LocalTime.parse(time));
                boolean past = !at.isAfter(now);
                String taskId = reminders.upsertTask(planId, at, past ? "SKIPPED" : "PENDING");
                if (past) {
                    reminders.insertRecord(UUID.randomUUID().toString(), taskId, "SKIPPED",
                        detail.medicineName(), reviewer.getId(), role, "复核通过时该时间点已过");
                }
            }
        }
    }

    /** 与 AuditService 同一口径：取角色排序后的第一个 */
    private static String actorRole(User user) {
        return user.getRoles().stream().map(Role::getCode).sorted().findFirst().orElse("USER");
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

    private static AdminDtos.InstitutionItem toItem(AdminRepository.InstitutionRow row) {
        return new AdminDtos.InstitutionItem(
            row.id(), row.name(), row.institutionCode(), row.status(), row.createdAt());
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
     * 长度上限必须在这里挡：库里 name 是 VARCHAR(160)、institution_code 是 VARCHAR(64)，
     * 超长会让 INSERT 抛数据库异常 → 接口 500。管理员看到"系统错误"，
     * 而真实原因只是"名字太长"——本可以一句话说清，也不该被记成服务端故障。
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
}
