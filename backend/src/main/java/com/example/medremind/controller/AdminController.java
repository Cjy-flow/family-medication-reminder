package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.service.AdminService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    /** 审计日志分页查询。action / result / keyword 可选。 */
    @GetMapping("/audit-logs")
    public AdminDtos.AuditLogPage auditLogs(@RequestParam(required = false) String action,
                                            @RequestParam(required = false) String result,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize) {
        return admin.auditLogs(action, result, keyword, page, pageSize);
    }
}
