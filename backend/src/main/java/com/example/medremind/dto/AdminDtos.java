package com.example.medremind.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 管理后台（/api/v1/admin/**）的请求与响应结构。
 *
 * 字段名以 docs/api-contract.md 与前端 mock 为依据——前端视图是照着它写的，
 * 这里改名不会报错，只会让页面某几列静静空掉。
 */
public final class AdminDtos {
    private AdminDtos() { }

    /**
     * 安全告警。
     *
     * alarmTypeLabel 由服务端下发，而不是让前端维护字典：
     * 告警类型是安全侧会持续新增的代码值，前端字典一旦落后，
     * 管理页就会把「越权写入尝试」显示成一串裸枚举值——而管理页恰恰是最不该让人看不懂的地方。
     */
    public record AlarmItem(
        String id,
        String alarmType,
        String alarmTypeLabel,
        String riskLevel,
        @JsonInclude(JsonInclude.Include.NON_NULL) String triggerUserName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String targetProfileName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String targetMedicineName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String requestSummary,
        String status,
        boolean restrictionActive,
        String triggeredAt,
        List<AlarmActionView> actions) { }

    /** 告警处置记录。只下发操作人显示名，不下发账号 id——管理页展示不需要它。 */
    public record AlarmActionView(
        String id,
        String action,
        String operatorName,
        String resultNote,
        String createdAt) { }

    /**
     * 处置告警。
     *
     * 只有两个字段：动作与说明。风险等级、限制开关、状态流转都由服务端按动作推导，
     * 不接受客户端指定——否则"把 HIGH 告警标成已关闭"就成了调用方可选的参数。
     */
    public record AlarmActionRequest(@NotBlank String action, @NotBlank String resultNote) { }

    /** 医疗机构。id 一并下发，页面把它作为次要信息展示，便于运维核对。 */
    public record InstitutionItem(
        String id,
        String name,
        String institutionCode,
        String status,
        String createdAt) { }

    public record CreateInstitutionRequest(@NotBlank String name, @NotBlank String institutionCode,
        @Pattern(regexp="HOSPITAL|CLINIC") String institutionType) { }

    /**
     * 用户清单条目。
     *
     * 让前端各自拼一遍，迟早出现两个页面把同一个人显示成两种身份。
     *
     * 不下发密码哈希、也不下发密码是否被重置过的历史——管理页只需要知道
     * "这个人现在是不是还挂着临时密码"（mustChangePassword）。
     */
    public record UserItem(
        String id,
        String username,
        String displayName,
        String status,
        List<String> roles,
        String roleLabel,
        boolean mustChangePassword,
        /** 这个账号是否在登录页提交过"忘记密码"申请（待处理） */
        boolean pendingResetRequest,
        String createdAt,
        boolean testAccount) { }

    public record CreateTestUserRequest(
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9_]{4,64}$", message = "用户名须为4至64位字母、数字或下划线") String username,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String password,
        @NotBlank @Size(max = 100) String displayName) { }

    public record TestPasswordRequest(@NotBlank @Size(min = 8, max = 72) String password) { }
    public record CloseUserRequest(@NotBlank String confirmedUsername) { }
    public record UserStatusRequest(@NotBlank String confirmedUsername, @NotBlank @Size(max=300) String reason) { }

    /**
     * 批量清理历史注销账号的结果。
     *
     * skipped 是"经手过公共数据、不能直接删"的用户名：它们会被保留为停用状态，
     * 管理员需要先处理那些公共记录，再回到详情页单独删除。
     */
    public record PurgeClosedAccountsResult(int deleted, List<String> skipped) { }

    /**
     * 重置密码的结果。
     *
     * initialPassword 是固定初始密码（11112222）的明文回显，只为让管理员
     * 不用记这个常量也能原样转告用户。它不是"只有这一次能看到"的凭据：
     * 库里存的是 BCrypt 哈希，审计日志里不记录密码本身，详见 AdminService.resetPassword。
     */
    public record ResetPasswordResult(
        String userId,
        String username,
        String displayName,
        String initialPassword) { }

    /** 审计日志分页。前端视图读的是 total / items，其余两项便于分页控件对齐。 */
    public record AuditLogPage(
        long total,
        int page,
        int pageSize,
        List<AuditLogItem> items) { }

    /**
     * 审计日志条目。
     *
     * targetName / detail / ip 三项在库里存在 audit_logs.summary 这个 JSON 里，
     * 由各业务模块按自己的语境写入，因此都可能缺失——缺失时整项省略，让前端渲染成空白，
     * 而不是下发 "null" 这样的字符串上去。
     */
    public record AuditLogItem(
        String id,
        String operatorName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String operatorRole,
        String action,
        String targetType,
        @JsonInclude(JsonInclude.Include.NON_NULL) String targetName,
        String result,
        @JsonInclude(JsonInclude.Include.NON_NULL) String detail,
        @JsonInclude(JsonInclude.Include.NON_NULL) String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String ip,
        String createdAt) { }
}
