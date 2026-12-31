package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.service.AdminService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理后台接口。
 *
 * 这里刻意不再加 @PreAuthorize("hasRole('ADMIN')")：路径级规则已经写在
 * SecurityConfig 的 ADMIN_PATHS = /api/v1/admin/** 上。同一条权限约束留两份实现，
 * 迟早会漂开，而漂开的方向通常是"新增接口时忘了加注解"——恰好是最不容易被发现的那种。
 *
 * @see com.example.medremind.security.SecurityConfig
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    /* ---------------------------------- 告警 ---------------------------------- */

    /** 安全告警列表。status / riskLevel 可选，取值不合法直接 400。 */
    @GetMapping("/alarms")
    public List<AdminDtos.AlarmItem> alarms(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String riskLevel) {
        return admin.alarms(status, riskLevel);
    }

    /**
     * 处置告警，返回处置后的告警。
     *
     * 请求体只含动作与说明：状态流转、限制开关由服务端按动作推导。
     * 让客户端指定"处置后是什么状态"，等于把"把高危告警直接标成已关闭"变成可选参数。
     */
    @PostMapping("/alarms/{id}/actions")
    public AdminDtos.AlarmItem alarmAction(@AuthenticationPrincipal User user,
                                           @PathVariable String id,
                                           @Valid @RequestBody AdminDtos.AlarmActionRequest request) {
        return admin.alarmAction(user, id, request.action(), request.resultNote());
    }

    /* -------------------------------- 用户清单 -------------------------------- */

    /**
     * 用户清单：用户名、昵称、角色、状态，以及"是否还挂着临时密码"。
     *
     * 只读，不分页：这是校内原型，账号量级是几十个。
     * 真要长到需要分页，前端那个客户端搜索框也得一起改成服务端过滤，
     * 否则"搜不到"会被读成"这个人不存在"。
     */
    @GetMapping("/users")
    public List<AdminDtos.UserItem> users() {
        return admin.users();
    }

    /**
     * 重置指定用户的密码为一次性临时密码。
     *
     * 用 POST 而不是 PUT/PATCH：这不是"把密码改成某个值"，
     * 而是"请服务端生成一份新凭据并把原密码作废"，请求体里没有任何密码字段。
     */
    @PostMapping("/users/{id}/reset-password")
    public AdminDtos.ResetPasswordResult resetPassword(@AuthenticationPrincipal User user,
                                                       @PathVariable String id) {
        return admin.resetPassword(user, id);
    }

    /**
     * 忽略某人提交的重置申请（按账号定位，前端只看得到"谁有申请"）。
     *
     * 与"重置密码"分开：申请是匿名提交的，管理员无法先确认对方是不是本人；
     * 遇到明显无效的申请（输错账号、重复提交），唯一的替代动作是"真的把密码重置掉"，
     * 那比忽略更糟。
     */
    @PostMapping("/users/{id}/reset-request/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dismissResetRequest(@AuthenticationPrincipal User user, @PathVariable String id) {
        admin.dismissResetRequest(user, id);
    }

    /* --------------------------------- 审计日志 -------------------------------- */

    @PostMapping("/users/test")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminDtos.UserItem createTestUser(@AuthenticationPrincipal User user,
                                             @Valid @RequestBody AdminDtos.CreateTestUserRequest request) {
        return admin.createTestUser(user, request);
    }

    @PostMapping("/users/{id}/test-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setTestPassword(@AuthenticationPrincipal User user, @PathVariable String id,
                                @Valid @RequestBody AdminDtos.TestPasswordRequest request) {
        admin.setTestPassword(user, id, request);
    }

    @PostMapping("/users/{id}/close-account")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeUser(@AuthenticationPrincipal User user, @PathVariable String id,
                          @Valid @RequestBody AdminDtos.CloseUserRequest request) {
        admin.closeUser(user, id, request);
    }
    @PostMapping("/users/{id}/ban")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void banUser(@AuthenticationPrincipal User user,@PathVariable String id,@Valid @RequestBody AdminDtos.UserStatusRequest request){admin.changeUserStatus(user,id,request,true);}
    @PostMapping("/users/{id}/unban")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unbanUser(@AuthenticationPrincipal User user,@PathVariable String id,@Valid @RequestBody AdminDtos.UserStatusRequest request){admin.changeUserStatus(user,id,request,false);}

    /**
     * 批量清理旧版注销留下的"已停用"账号（物理删除，用户名随之释放）。
     *
     * 返回删除数量与被跳过的用户名；某个账号经手过公共数据时会跳过而不是强删。
     */
    @PostMapping("/users/closed/purge")
    public AdminDtos.PurgeClosedAccountsResult purgeClosedUsers(@AuthenticationPrincipal User user) {
        return admin.purgeClosedAccounts(user);
    }

    /**
     * 提醒投递台账（含虚拟短信箱）分页查询。channel / status / keyword 可选。
     * 只读；模拟短信渠道固定为 channel=SMS_DEMO，由前端筛选项传入。
     */
    @GetMapping("/deliveries")
    public AdminDtos.DeliveryPage deliveries(@RequestParam(required = false) String channel,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int pageSize) {
        return admin.reminderDeliveries(channel, status, keyword, page, pageSize);
    }

    /** 审计日志分页查询。action / result / keyword 可选。 */
    @GetMapping("/audit-logs")
    public AdminDtos.AuditLogPage auditLogs(@RequestParam(required = false) String action,
                                            @RequestParam(required = false) String result,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize) {
        return admin.auditLogs(action, result, keyword, page, pageSize);
    }

    /* ------------------------------ 药品目录维护 ------------------------------ */

    /** 管理端药品清单：status / keyword 可选，过滤放在 SQL 里而不是查完再筛。 */
    @GetMapping("/medicines")
    public List<AdminDtos.MedicineAdminItem> adminMedicines(@RequestParam(required = false) String status,
                                                            @RequestParam(required = false) String keyword) {
        return admin.adminMedicines(status, keyword);
    }

    @PostMapping("/medicines")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminDtos.MedicineAdminItem createMedicine(@AuthenticationPrincipal User user,
                                                      @Valid @RequestBody AdminDtos.MedicineAdminRequest request) {
        return admin.createMedicine(user, request);
    }

    @PutMapping("/medicines/{id}")
    public AdminDtos.MedicineAdminItem updateMedicine(@AuthenticationPrincipal User user,
                                                      @PathVariable String id,
                                                      @Valid @RequestBody AdminDtos.MedicineAdminRequest request) {
        return admin.updateMedicine(user, id, request);
    }

    /** 上下架单独成接口：状态流转要与"编辑资料"分开记审计。 */
    @PostMapping("/medicines/{id}/status")
    public AdminDtos.MedicineAdminItem changeMedicineStatus(@AuthenticationPrincipal User user,
                                                            @PathVariable String id,
                                                            @Valid @RequestBody AdminDtos.MedicineStatusRequest request) {
        return admin.changeMedicineStatus(user, id, request);
    }

    /* ------------------------------ 分类版本维护 ------------------------------ */

    @GetMapping("/medicine-categories")
    public List<AdminDtos.CategoryItem> medicineCategories() {
        return admin.medicineCategories();
    }

    /** id 为空新建、非空修改；activeVersion 变化会留一条版本记录。 */
    @PostMapping("/medicine-categories")
    public AdminDtos.CategoryItem saveCategory(@AuthenticationPrincipal User user,
                                               @Valid @RequestBody AdminDtos.CategoryRequest request) {
        return admin.saveCategory(user, request);
    }

    /* ------------------------------ 相互作用维护 ------------------------------ */

    @GetMapping("/medicine-interactions")
    public List<AdminDtos.InteractionItem> interactions() {
        return admin.interactions();
    }

    @PostMapping("/medicine-interactions")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminDtos.InteractionItem createInteraction(@AuthenticationPrincipal User user,
                                                       @Valid @RequestBody AdminDtos.InteractionRequest request) {
        return admin.createInteraction(user, request);
    }

    @PutMapping("/medicine-interactions/{id}")
    public AdminDtos.InteractionItem updateInteraction(@AuthenticationPrincipal User user,
                                                       @PathVariable String id,
                                                       @Valid @RequestBody AdminDtos.InteractionRequest request) {
        return admin.updateInteraction(user, id, request);
    }

    @PostMapping("/medicine-interactions/{id}/status")
    public AdminDtos.InteractionItem changeInteractionStatus(@AuthenticationPrincipal User user,
                                                             @PathVariable String id,
                                                             @Valid @RequestBody AdminDtos.InteractionStatusRequest request) {
        return admin.changeInteractionStatus(user, id, request);
    }

    /* -------------------------------- 站点公告 -------------------------------- */

    @GetMapping("/announcements")
    public List<AdminDtos.AnnouncementItem> announcements() {
        return admin.announcements();
    }

    /** 单条公告详情：管理端查看与编辑共用，返回与用户端一致的书信字段。 */
    @GetMapping("/announcements/{id}")
    public AdminDtos.AnnouncementItem announcement(@PathVariable String id) {
        return admin.announcement(id);
    }

    @PostMapping("/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminDtos.AnnouncementItem publishAnnouncement(@AuthenticationPrincipal User user,
                                                          @Valid @RequestBody AdminDtos.AnnouncementRequest request) {
        return admin.publishAnnouncement(user, request);
    }

    /** 编辑并重新发布：更新原公告并刷新发布时间，替换旧的已发布版本。 */
    @PutMapping("/announcements/{id}")
    public AdminDtos.AnnouncementItem updateAnnouncement(@AuthenticationPrincipal User user,
                                                         @PathVariable String id,
                                                         @Valid @RequestBody AdminDtos.AnnouncementRequest request) {
        return admin.updateAnnouncement(user, id, request);
    }

    /** 下架不物理删除：历史公告仍可按 id 追溯，列表默认按创建时间倒序。 */
    @PostMapping("/announcements/{id}/offline")
    public AdminDtos.AnnouncementItem offlineAnnouncement(@AuthenticationPrincipal User user,
                                                          @PathVariable String id) {
        return admin.offlineAnnouncement(user, id);
    }

    /* ------------------------------ 问答审核 ------------------------------ */

    /** status 同时支持复核状态（PENDING/REVIEWED/FLAGGED）与对话状态（ACTIVE/CLOSED）。 */
    @GetMapping("/ai-conversations")
    public AdminDtos.AiConversationPage aiConversations(@RequestParam(required = false) String status,
                                                        @RequestParam(required = false) String userId,
                                                        @RequestParam(defaultValue = "1") int page,
                                                        @RequestParam(defaultValue = "10") int pageSize) {
        return admin.aiConversations(status, userId, page, pageSize);
    }

    @GetMapping("/ai-conversations/{id}/messages")
    public List<AdminDtos.AiMessageItem> aiMessages(@PathVariable String id) {
        return admin.aiMessages(id);
    }

    @PostMapping("/ai-conversations/{id}/review")
    public AdminDtos.AiConversationItem reviewAiConversation(@AuthenticationPrincipal User user,
                                                             @PathVariable String id,
                                                             @Valid @RequestBody AdminDtos.AiConversationReviewRequest request) {
        return admin.reviewAiConversation(user, id, request);
    }

    @DeleteMapping("/ai-conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAiConversation(@AuthenticationPrincipal User user, @PathVariable String id) {
        admin.deleteAiConversation(user, id);
    }

    @GetMapping("/medicines/{medicineId}/leaflets")
    public List<AdminDtos.LeafletView> leaflets(@PathVariable String medicineId) {
        return admin.leaflets(medicineId);
    }

    @PostMapping("/medicines/{medicineId}/leaflets")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminDtos.LeafletView createLeaflet(@AuthenticationPrincipal User user, @PathVariable String medicineId,
                                               @Valid @RequestBody AdminDtos.LeafletRequest request) {
        return admin.createLeaflet(user, medicineId, request);
    }

    @PutMapping("/leaflets/{id}")
    public AdminDtos.LeafletView updateLeaflet(@AuthenticationPrincipal User user, @PathVariable String id,
                                               @Valid @RequestBody AdminDtos.LeafletRequest request) {
        return admin.updateLeaflet(user, id, request);
    }

    @PostMapping("/leaflets/{id}/status")
    public AdminDtos.LeafletView setLeafletStatus(@AuthenticationPrincipal User user, @PathVariable String id,
                                                  @Valid @RequestBody AdminDtos.LeafletStatus request) {
        return admin.setLeafletStatus(user, id, request.status());
    }
}
