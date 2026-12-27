package com.example.medremind.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record AdminLoginRequest(@NotBlank String username, @NotBlank String password) { }
    public record PhonePasswordLoginRequest(@NotBlank String phone, @NotBlank String password) { }

    /**
     * 登录响应。
     *
     * currentProfileId 放在末尾是为了向后兼容：字段按名字读取，新增字段不影响既有调用方。
     * 没有它前端只能自己挑第一条档案当"当前档案"，多档案账号一登录就会显示错人。
     *
     * avatar / gender 同理追加在最后：前端登录后立刻要渲染头像，
     * 若只放在 /me 里，登录那一刻头像会先闪一下默认值再跳成自定义头像。
     */
    public record TokenResponse(String accessToken, String tokenType, long expiresIn, String userId,
                                String displayName, String username, List<String> roles, String currentProfileId,
                                String avatar, String gender,
                                /*
                                 * 密码是管理员重置出来的临时密码，必须先改密。
                                 * 放在登录响应里：登录是唯一能立刻把用户引到改密页的时机，
                                 * 等到第一个业务请求被 403 拦下再解释，用户已经点了一堆东西。
                                 */
                                boolean mustChangePassword,
                                /** 手机号验证码登录/微信绑定手机号时，是否为本次新建的账号 */
                                boolean newUser,
                                /** 脱敏手机号；纯用户名密码账号为 null */
                                String phoneMasked,
                                /** UNVERIFIED / PENDING / VERIFIED / FAILED */
                                String realNameStatus) { }

    /** currentProfileId 可能为 null：账号确实一条档案都没有，此时由前端引导去创建 */
    public record CurrentUserResponse(String id, String username, String displayName, List<String> roles,
                                      String currentProfileId, String avatar, String gender,
                                      /** 同上：刷新页面后前端要靠它判断该不该继续拦在改密页 */
                                      boolean mustChangePassword,
                                      /*
                                       * ---------- 小程序账号体系（V37） ----------
                                       * 手机号、实名信息只回脱敏值；完整值加密存库，任何接口都不回传。
                                       * wechatBound 只表示"是否绑定了微信 openid"，不回传 openid 本身。
                                       */
                                      String phoneMasked,
                                      String realNameStatus,
                                      String realNameMasked,
                                      String idCardMasked,
                                      boolean wechatBound,
                                      /*
                                       * 是否已有一份本人知道的密码（V45）。
                                       * false 时「修改密码」必然失败（库里只有随机占位哈希），
                                       * 前端应显示「设置密码」，并允许验证绑定手机号后首次设密。
                                       */
                                      boolean hasPassword) { }

    /**
     * 修改个人资料。
     *
     * username 允许改：JWT 的 subject 是用户 id 而不是用户名，改名不会让已签发的令牌失效。
     * 但它是登录用的标识，必须继续满足注册时的格式约束，并在服务层查重。
     *
     * gender / avatar 允许为空，表示"这次不改这一项"；
     * 头像接受预置编号（a1..a8）或上传接口返回的站内路径，具体由服务层校验。
     * 这里上限给到 255 是为了装下上传后的路径（约 55 字符，留足换存储方案的余量）。
     */
    public record UpdateProfileRequest(
        @NotBlank @Size(max = 100, message = "昵称最多 100 个字符") String displayName,
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9_]{4,64}$", message = "用户名须为4至64位字母、数字或下划线") String username,
        @Pattern(regexp = "^(MALE|FEMALE|OTHER|UNSPECIFIED)$", message = "性别取值不合法") String gender,
        @Size(max = 255) String avatar) { }

    /**
     * 修改密码：必须验一遍当前密码。
     *
     * 不验的话，一个被遗忘在别人设备上的登录态就能直接把账号密码改走——
     * 那等于把"记得密码"这道最后的门槛绕过去了。
     */
    /**
     * 忘记密码申请。
     *
     * note 是给管理员看的自由说明（"手机号换了""账号是我本人的"），可以不填。
     * 只限长度不限格式：这类说明写不清楚，管理员就没法判断该不该处理。
     */
    public record PasswordResetRequestRequest(
        @NotBlank @Size(max = 64, message = "用户名最多 64 个字符") String username,
        @Size(max = 200, message = "说明最多 200 个字符") String note) { }

    public record ChangePasswordRequest(
        @NotBlank String currentPassword,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String newPassword) { }

    /**
     * 手机号账号首次设置密码。
     *
     * 这条路径没有「当前密码」可验：库里存的是随机占位哈希，用户从不知道它。
     * 因此改验绑定手机号的短信验证码——证明「这个账号绑定的号码仍在你手上」，
     * 而不是仅凭一个可能被别人拿到的登录态就把账号密码定下来。
     *
     * scene 用 SET_PASSWORD，与登录码、绑定码互不通用。
     */
    public record SetPasswordRequest(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String code,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String newPassword) { }

    public record CloseAccountRequest(@NotBlank String currentPassword) { }
    public record UpdateAvatarRequest(
        @NotBlank @Pattern(regexp = "^(a[1-8]|DEFAULT)$", message = "请选择有效的预置头像") String avatar) { }

    /* ======================= 小程序手机号 / 微信 / 实名认证 ======================= */

    /**
     * 发送短信验证码。
     *
     * scene 决定验证码用途，三者的码互不通用：登录码不能拿去绑定微信，
     * 绑定码也不能拿去注册。默认 LOGIN 是为了兼容最简单的"直接登录"调用。
     */
    public record SmsSendRequest(
        @NotBlank @Size(max = 24, message = "手机号格式不正确") String phone,
        @Pattern(regexp = "^(LOGIN|REGISTER|BIND|SET_PASSWORD)$", message = "验证码场景不合法") String scene) { }

    public record PasswordResetCodeRequest(@NotBlank @Size(max = 24) String phone) { }
    public record PasswordResetVerifyRequest(@NotBlank @Size(max = 24) String phone,
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String code) { }
    public record PasswordResetTicket(String ticket, int expiresIn) { }
    public record PasswordResetCompleteRequest(
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{43}$", message = "重设凭证无效") String ticket,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String newPassword,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String confirmPassword) { }

    /**
     * 发送结果。
     *
     * demoCode 只在"演示环境 + Mock 通道 + 显式允许回传"时才有值；
     * 生产环境即使使用 Mock（被 DemoModeGuard 拦下）也不会走到这里。
     */
    public record SmsSendResponse(int expiresIn, int cooldownSeconds, boolean demo,
                                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                  String demoCode, String phoneMasked) { }

    /** 手机号 + 验证码登录：号码不存在时自动创建账号（毕设演示的核心流程） */
    public record PhoneLoginRequest(
        @NotBlank @Size(max = 24, message = "手机号格式不正确") String phone,
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String code,
        @Size(max = 100, message = "称呼最多 100 个字符") String displayName) { }

    /** 手机号注册：与登录分开，是为了"已注册"时能明确提示去登录，而不是静默登进老账号 */
    public record PhoneRegisterRequest(
        @NotBlank @Size(max = 24, message = "手机号格式不正确") String phone,
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String code,
        @NotBlank @Size(max = 100, message = "请填写称呼") String displayName) { }

    /**
     * 微信登录。
     *
     * deviceId 只在演示环境（没有 AppSecret）时用来派生稳定 openid；
     * 真实 code2session 链路会忽略它。前端传的是本地生成一次、长期保存的随机串。
     */
    public record WechatLoginRequest(
        @NotBlank @Size(max = 256, message = "微信登录凭证不合法") String code,
        @Size(max = 64, message = "设备标识过长") String deviceId,
        @Size(max = 100, message = "称呼最多 100 个字符") String displayName) { }

    /**
     * 微信登录结果。
     *
     * bound=true 时 session 有值，可直接进入小程序；
     * bound=false 时 bindTicket 是 10 分钟有效的一次性绑定凭证，
     * 前端拿着它去绑定手机号，不把 openid 暴露给客户端。
     */
    public record WechatLoginResponse(boolean bound, String bindTicket, long bindTicketExpiresIn,
                                      TokenResponse session, boolean demo) { }

    /** 微信登录后绑定手机号：openid 在 bindTicket 里，客户端不需要也不允许自己传 openid */
    public record WechatAccountLinkRequest(
        @NotBlank @Size(max = 256) String code,
        @Size(max = 128) String deviceId,
        @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String smsCode) { }

    public record WechatAccountLinkResponse(boolean bound, String phoneMasked) { }

    /**
     * 解除微信绑定：必须验证当前账号绑定手机号的短信验证码。
     *
     * 解绑会取消微信登录与本账号的关联，属于高风险操作。仅凭一个可能遗留在别人设备上的
     * 登录态就解绑是不够的——与首次绑定同样用短信验证码证明"手机号仍在本手上"。
     * 场景用 WECHAT_UNBIND，与绑定码互不通用。
     */
    public record WechatUnbindRequest(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String smsCode) { }

    public record WechatBindPhoneRequest(
        @NotBlank @Size(max = 512, message = "微信绑定凭证不合法") String bindTicket,
        @NotBlank @Size(max = 24, message = "手机号格式不正确") String phone,
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "验证码为 6 位数字") String code,
        @Size(max = 100, message = "称呼最多 100 个字符") String displayName) { }

    /**
     * 实名认证提交。
     *
     * 姓名允许中文、英文、间隔号与空格；身份证号只做长度上限，
     * 具体格式/出生日期/校验位在服务层用 GB 11643 算法校验。
     */
    public record RealNameSubmitRequest(
        @NotBlank @Pattern(regexp = "^[\\u4e00-\\u9fa5A-Za-z·'\\-\\s]{2,30}$", message = "姓名格式不正确")
        String realName,
        @NotBlank @Size(max = 32, message = "身份证号格式不正确") String idCardNo) { }

    /**
     * 实名认证状态。
     *
     * 四态：UNVERIFIED / PENDING / VERIFIED / FAILED。
     * pendingSecondsLeft 只在 PENDING 时有意义，前端据此轮询；
     * demoMode 为 true 时页面才展示"演示测试数据"，生产环境不会出现。
     */
    public record RealNameStatusResponse(String status, String realNameMasked, String idCardMasked,
                                         String verifiedAt, String failReason, int attemptsRemaining,
                                         long pendingSecondsLeft, boolean demoMode) { }
}
