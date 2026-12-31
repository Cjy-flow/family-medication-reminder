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

    /* ------------------------------ 药品目录维护 ------------------------------ */

    /**
     * 管理端药品条目。
     *
     * name 是库里的 generic_name（通用名），displayName 是展示名——前端列表两列都要显示。
     * 可选资料一律 NON_NULL：空字符串会从库里冒出来变成一行空白，
     * 而"没登记"和"登记了空值"在管理端看起来是同一件事。
     */
    public record MedicineAdminItem(
        String id,
        String name,
        String displayName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String tradeName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String dosageForm,
        @JsonInclude(JsonInclude.Include.NON_NULL) String manufacturer,
        @JsonInclude(JsonInclude.Include.NON_NULL) String approvalNumber,
        String categoryId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String categoryType,
        @JsonInclude(JsonInclude.Include.NON_NULL) String categoryName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String barcode,
        @JsonInclude(JsonInclude.Include.NON_NULL) String spec,
        @JsonInclude(JsonInclude.Include.NON_NULL) String batchNo,
        @JsonInclude(JsonInclude.Include.NON_NULL) String applicablePopulation,
        @JsonInclude(JsonInclude.Include.NON_NULL) String expiryDate,
        int leafletCount,
        int publishedLeafletCount,
        String status) { }

    /** 新建/编辑药品。status 由独立的上下架接口流转，这里只接受合法枚举值。 */
    public record MedicineAdminRequest(
        @NotBlank @Size(max = 160) String name,
        @NotBlank @Size(max = 160) String displayName,
        @Size(max = 160) String tradeName,
        @Size(max = 64) String dosageForm,
        @Size(max = 160) String manufacturer,
        @Size(max = 64) String approvalNumber,
        @NotBlank String categoryId,
        @Size(max = 64) String barcode,
        @Size(max = 120) String spec,
        @Size(max = 64) String batchNo,
        @Size(max = 200) String applicablePopulation,
        @Size(max = 32) String expiryDate,
        @Pattern(regexp = "DRAFT|PUBLISHED|RETIRED") String status) { }

    /** 药品上下架：只接受状态，不接受其他字段，避免"顺手改一下名称"混进状态流转。 */
    public record MedicineStatusRequest(@NotBlank @Pattern(regexp = "DRAFT|PUBLISHED|RETIRED") String status) { }

    /* ------------------------------ 分类与目录版本 ------------------------------ */

    public record CategoryItem(
        String id,
        String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) String code,
        @JsonInclude(JsonInclude.Include.NON_NULL) String categoryType,
        int activeVersion,
        String status) { }

    /** id 为空是新建、非空是修改；activeVersion 变化时会写一条版本留痕。 */
    public record CategoryRequest(
        String id,
        @NotBlank @Size(max = 100) String name,
        @Size(max = 64) String code,
        @Size(max = 32) String categoryType,
        int activeVersion,
        @Pattern(regexp = "ACTIVE|INACTIVE") String status) { }

    /* ------------------------------ 相互作用维护 ------------------------------ */

    /**
     * 相互作用条目。drugA 是目录内药品 id，drugB 是对方通用名（可能不在目录里）。
     * sourceTitle/sourceVersion 必须随条目一起下发：没有来源的提示不该出现在用药页面。
     */
    public record InteractionItem(
        String id,
        String drugA,
        String drugB,
        String risk,
        @JsonInclude(JsonInclude.Include.NON_NULL) String summary,
        @JsonInclude(JsonInclude.Include.NON_NULL) String advice,
        String sourceTitle,
        String sourceVersion,
        String status) { }

    public record InteractionRequest(
        @NotBlank String drugA,
        @NotBlank String drugB,
        @NotBlank @Pattern(regexp = "HIGH|MEDIUM|LOW") String risk,
        @NotBlank @Size(max = 200) String sourceTitle,
        @NotBlank @Size(max = 64) String sourceVersion,
        @Pattern(regexp = "ACTIVE|INACTIVE") String status,
        @Size(max = 500) String summary,
        @Size(max = 500) String advice) { }

    public record InteractionStatusRequest(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) { }

    /* -------------------------------- 站点公告 -------------------------------- */

    public record AnnouncementItem(
        String id,
        String title,
        String content,
        @JsonInclude(JsonInclude.Include.NON_NULL) String salutation,
        @JsonInclude(JsonInclude.Include.NON_NULL) String signature,
        @JsonInclude(JsonInclude.Include.NON_NULL) String signDate,
        String status,
        @JsonInclude(JsonInclude.Include.NON_NULL) String publishedBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String publishedAt,
        String createdAt,
        String updatedAt) { }

    /** 可选生效时间，留空使用数据库当前时间。salutation/signature/signDate 为书信格式的称呼、落款署名与落款日期，均可空。 */
    public record AnnouncementRequest(
        @NotBlank @Size(max = 200) String title,
        @Size(max = 200) String salutation,
        @NotBlank String content,
        @Size(max = 200) String signature,
        @Size(max = 100) String signDate,
        @jakarta.validation.constraints.Future java.time.LocalDateTime publishedAt) {
        public AnnouncementRequest(String title, String content) { this(title, null, content, null, null, null); }
    }

    /* ------------------------------ 问答审核 ------------------------------ */

    /**
     * 管理端问答条目。userId 是库里的 requester_id（提问人 id），
     * 与列表查询参数 userId 同名，便于前端直接回显筛选条件。
     */
    public record AiConversationItem(
        String id,
        String userId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String userName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String profileId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String profileName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String title,
        String status,
        String reviewStatus,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reviewedBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reviewedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reviewNote,
        String createdAt,
        int messageCount,
        @JsonInclude(JsonInclude.Include.NON_NULL) String lastUserQuestion) { }

    public record AiConversationPage(
        long total,
        int page,
        int pageSize,
        List<AiConversationItem> items) { }

    public record AiMessageItem(
        String id,
        String role,
        String content,
        @JsonInclude(JsonInclude.Include.NON_NULL) String refusalReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) String imageId,
        String createdAt) { }

    /** status 为 REVIEWED 或 FLAGGED；note 可空，但 FLAGGED 时建议填写原因。 */
    public record AiConversationReviewRequest(
        @NotBlank @Pattern(regexp = "REVIEWED|FLAGGED") String status,
        @Size(max = 500) String note) { }

    /* ------------------------------ 提醒投递台账 ------------------------------ */

    /**
     * 管理端只读的提醒投递记录（含模拟短信箱）。
     *
     * 刻意不下发 user_id / openid / 手机号 / 档案与药品明细：排查送达只需要知道
     * "发给谁（显示名）、走哪个渠道、结果如何、重试几次、为什么被跳过"。
     * 投递备注由服务端写入，本身已不含姓名、药名或用量。
     */
    public record DeliveryItem(
        String id,
        String channel,
        String status,
        int attempts,
        @JsonInclude(JsonInclude.Include.NON_NULL) String note,
        @JsonInclude(JsonInclude.Include.NON_NULL) String recipientName,
        String createdAt,
        String updatedAt) { }

    public record DeliveryPage(
        long total,
        int page,
        int pageSize,
        List<DeliveryItem> items) { }

    public record LeafletRequest(@NotBlank @Size(max = 200) String title,
                                 @NotBlank @Size(max = 64) String versionLabel,
                                 @Size(max = 65535) String content,
                                 @Size(max = 65535) String ingredients,
                                 @Size(max = 65535) String indications,
                                 @Size(max = 65535) String dosage,
                                 @Size(max = 65535) String contraindications,
                                 @Size(max = 65535) String adverseReactions,
                                 @Size(max = 65535) String precautions,
                                 @Size(max = 65535) String specialPopulations,
                                 @Size(max = 65535) String interactions) { }

    public record LeafletStatus(@NotBlank @Pattern(regexp = "DRAFT|PUBLISHED|RETIRED") String status) { }

    public record LeafletView(String id, String medicineId, String title, String versionLabel,
                              String content, String ingredients, String indications, String dosage,
                              String contraindications, String adverseReactions, String precautions,
                              String specialPopulations, String interactions,
                              String status, String reviewedBy, String reviewerName,
                              String publishedAt) { }
}
