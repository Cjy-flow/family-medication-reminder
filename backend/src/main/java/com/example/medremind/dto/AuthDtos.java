package com.example.medremind.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AuthDtos {
    private AuthDtos() { }
    public record RegisterRequest(
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9_]{4,64}$", message = "用户名须为4至64位字母、数字或下划线") String username,
        @NotBlank @Size(min = 8, max = 72, message = "密码长度须为8至72位") String password,
        @NotBlank @Size(max = 100) String displayName) { }
    public record LoginRequest(@NotBlank String username, @NotBlank String password) { }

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
                                boolean mustChangePassword) { }

    /** currentProfileId 可能为 null：账号确实一条档案都没有，此时由前端引导去创建 */
    public record CurrentUserResponse(String id, String username, String displayName, List<String> roles,
                                      String currentProfileId, String avatar, String gender,
                                      /** 同上：刷新页面后前端要靠它判断该不该继续拦在改密页 */
                                      boolean mustChangePassword) { }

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

    public record CloseAccountRequest(@NotBlank String currentPassword) { }
    public record UpdateAvatarRequest(
        @NotBlank @Pattern(regexp = "^(a[1-8]|DEFAULT)$", message = "请选择有效的预置头像") String avatar) { }
}
