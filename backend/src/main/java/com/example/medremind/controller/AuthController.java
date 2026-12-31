package com.example.medremind.controller;

import com.example.medremind.domain.User;
import com.example.medremind.domain.RevokedLoginSession;
import com.example.medremind.repository.RevokedSessionRepository;
import com.example.medremind.dto.AuthDtos.*;
import com.example.medremind.dto.ProfileDtos;
import com.example.medremind.service.AuthService;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.PasswordResetService;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.Authentication;
import com.example.medremind.security.JwtAuthenticationFilter.SessionDetails;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final AuthService auth;
    private final MedicationProfileService profiles;
    private final PasswordResetService passwordResets;
    private final RevokedSessionRepository revoked;
    public AuthController(AuthService auth, MedicationProfileService profiles, PasswordResetService passwordResets,
                          RevokedSessionRepository revoked) {
        this.revoked = revoked;
        this.auth = auth; this.profiles = profiles; this.passwordResets = passwordResets;
    }
    @PostMapping("/auth/admin/login") public TokenResponse adminLogin(@Valid @RequestBody AdminLoginRequest req) { return auth.adminLogin(req); }

    @PostMapping("/auth/login/phone/password")
    public TokenResponse loginByPhonePassword(@Valid @RequestBody PhonePasswordLoginRequest req) {
        return auth.loginByPhonePassword(req);
    }

    /* ---------------- 小程序：手机号 + 短信验证码 / 微信登录 ---------------- */

    /**
     * 发送短信验证码（匿名）。
     *
     * 演示环境返回 demoCode 供前端自动填入；生产环境 DemoModeGuard 会拒绝以 mock 通道启动，
     * 因此这条响应里不会出现"验证码明文"这种东西。
     */
    @PostMapping("/auth/sms/send")
    public SmsSendResponse sendSmsCode(@Valid @RequestBody SmsSendRequest req) {
        return auth.sendSmsCode(req);
    }

    /** 手机号 + 验证码登录；号码未注册时仅发放短时注册凭证 */
    @PostMapping("/auth/login/phone")
    public Object loginByPhone(@Valid @RequestBody PhoneLoginRequest req) {
        return auth.loginBySms(req);
    }

    /** 手机号 + 验证码注册；已注册返回 409，引导用户直接登录 */
    @PostMapping("/auth/register/phone")
    public ResponseEntity<Object> registerByPhone(@Valid @RequestBody PhoneRegisterRequest req) {
        return ResponseEntity.ok(auth.registerBySms(req));
    }

    /**
     * 微信登录：已绑定手机号直接返回令牌；未绑定返回 bindTicket。
     * 个人主体小程序拿不到 getPhoneNumber 的读号权限，因此采用"微信登录 → 绑定手机号"流程。
     */
    @PostMapping("/auth/wechat/login")
    public WechatLoginResponse wechatLogin(@Valid @RequestBody WechatLoginRequest req) {
        return auth.wechatLogin(req);
    }

    /** 历史微信绑号只允许关联已完成注册的账号 */
    @PostMapping("/auth/wechat/bind-phone")
    public TokenResponse bindWechatPhone(@Valid @RequestBody WechatBindPhoneRequest req) {
        return auth.bindWechatPhone(req);
    }

    @PostMapping("/me/wechat/bind/code")
    public ResponseEntity<SmsSendResponse> sendWechatAccountCode(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.sendWechatAccountCode(user));
    }

    @PostMapping("/me/wechat/bind")
    public WechatAccountLinkResponse linkCurrentWechat(@AuthenticationPrincipal User user,
        Authentication authentication, @Valid @RequestBody WechatAccountLinkRequest request) {
        boolean recent = authentication.getDetails() instanceof SessionDetails details
            && details.recentPhoneVerification();
        return auth.linkCurrentWechat(user, recent, request);
    }

    /** 解绑前先给绑定手机号发短信验证码；场景与绑定隔离，未绑定微信时拒绝 */
    @PostMapping("/me/wechat/unbind/code")
    public ResponseEntity<SmsSendResponse> sendWechatUnbindCode(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.sendWechatUnbindCode(user));
    }

    /** 解绑微信：验短信码 + 已绑定手机号（解绑后仍有兜底登录方式） */
    @PostMapping("/me/wechat/unbind")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unbindWechat(@AuthenticationPrincipal User user, @Valid @RequestBody WechatUnbindRequest req) {
        auth.unbindWechat(user, req);
    }

    /** 实名认证状态：未认证 / 认证中 / 已认证 / 认证失败 */
    @GetMapping("/me/real-name")
    public RealNameStatusResponse realNameStatus(@AuthenticationPrincipal User user) {
        return auth.realNameStatus(user);
    }

    /** 提交实名认证：本地做 GB 11643 校验，核验由 RealNameProvider 完成 */
    @PostMapping("/me/real-name")
    public RealNameStatusResponse submitRealName(@AuthenticationPrincipal User user,
                                                 @Valid @RequestBody RealNameSubmitRequest req) {
        return auth.submitRealName(user, req);
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @org.springframework.transaction.annotation.Transactional
    public void logout(Authentication authentication) {
        if (authentication != null && authentication.getDetails() instanceof SessionDetails session) {
            revoked.deleteByExpiresAtBefore(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));
            revoked.save(new RevokedLoginSession(session.digest(), session.expiresAt()));
        }
    }
    @GetMapping("/me") public CurrentUserResponse me(@AuthenticationPrincipal User user) { return auth.current(user); }

    @GetMapping("/me/account-closure")
    public java.util.Map<String, Object> accountClosure(@AuthenticationPrincipal User user) {
        return auth.accountClosure(user);
    }

    @PostMapping("/me/close-account")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeAccount(@AuthenticationPrincipal User user, @Valid @RequestBody CloseAccountRequest req) {
        auth.closeAccount(user, req);
    }

    /**
     * 忘记密码：匿名提交一条"请管理员帮我重置"的申请。
     *
     * 放在 /auth/** 下是因为提交申请的人进不了系统（密码忘了），这条路径必须允许匿名访问。
     * 返回 202 且没有响应体，不管账号是否存在都一样——见 PasswordResetService.submit 的说明，
     * 这里不能给出"账号不存在"这类区分，否则就成了公开的用户名探测器。
     * 真正做到这一点的前提是：前端提示文案也必须与账号是否存在无关。
     */
    @PostMapping("/auth/password-reset-requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestPasswordReset(@Valid @RequestBody PasswordResetRequestRequest req) {
        passwordResets.submit(req.username(), req.note());
    }

    /**
     * 修改个人资料（昵称、用户名、性别、头像）。
     *
     * 用 PUT 而不是 PATCH：CORS 白名单里只放行了 GET/POST/PUT/DELETE/OPTIONS，
     * 为了一个部分更新再去放开 PATCH 没有收益——这里的语义本来就是"提交整份资料"。
     */
    @PutMapping("/me/profile")
    public CurrentUserResponse updateProfile(@AuthenticationPrincipal User user,
                                             @Valid @RequestBody UpdateProfileRequest req) {
        return auth.updateProfile(user, req);
    }

    /**
     * 上传头像图片（multipart，字段名 file）。
     *
     * 单独一个端点而不是塞进 PUT /me/profile：那份请求是 JSON，
     * 而图片必须走 multipart；混在一起就得为同一个"改资料"维护两套请求体格式，
     * 前端还得先判断"这次是不是带了文件"。
     *
     * 上传成功即生效（返回更新后的完整资料），不需要再点一次"保存资料"——
     * 图片在选中的那一刻就已经传上去了，用户不会再等第二次确认。
     */
    @PostMapping(value = "/me/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CurrentUserResponse uploadAvatar(@AuthenticationPrincipal User user,
                                            @RequestPart("file") MultipartFile file) {
        return auth.updateAvatar(user, file);
    }

    @PutMapping("/me/avatar")
    public CurrentUserResponse updateAvatarPreset(@AuthenticationPrincipal User user,
                                                  @Valid @RequestBody UpdateAvatarRequest req) {
        return auth.updateAvatarPreset(user, req);
    }

    /** 修改密码。成功返回 204，且不回传任何内容——密码相关的东西不该出现在响应里 */
    @PostMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@AuthenticationPrincipal User user, @Valid @RequestBody ChangePasswordRequest req) {
        auth.changePassword(user, req);
    }

    /**
     * 手机号账号首次设置密码：先给绑定手机号发验证码。
     *
     * 请求体为空：号码只能来自当前账号，不能让客户端指定发给谁。
     */
    @PostMapping("/me/password/code")
    public SmsSendResponse sendPasswordCode(@AuthenticationPrincipal User user) {
        return auth.sendPasswordCode(user);
    }

    /** 手机号账号首次设置密码：验证短信验证码后写入新密码 */
    @PostMapping("/me/password/set")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPassword(@AuthenticationPrincipal User user, @Valid @RequestBody SetPasswordRequest req) {
        auth.setPassword(user, req);
    }

    /**
     * 切换当前用药档案。
     *
     * 这个接口之前只有前端 mock，真后端没有——档案列表已经走真库（id 是真 UUID），
     * 而切换会降级到演示数据、在演示数据集里找不到这个 UUID，于是抛"无权切换"，
     * 界面表现就是点了按钮没反应。补齐后前端不需要任何改动。
     *
     * 权限在服务层重新判定（前端明确不做权限推断），因此这里不接收也不信任任何权限字段。
     */
    @PostMapping("/me/current-profile")
    public ProfileDtos.SwitchProfileResponse switchCurrentProfile(@AuthenticationPrincipal User user,
                                                                 @Valid @RequestBody ProfileDtos.SwitchProfileRequest req) {
        return profiles.switchCurrentProfile(user, req.profileId());
    }

    @GetMapping("/health") public java.util.Map<String, String> health() { return java.util.Map.of("status", "UP", "service", "medremind-backend"); }
}
