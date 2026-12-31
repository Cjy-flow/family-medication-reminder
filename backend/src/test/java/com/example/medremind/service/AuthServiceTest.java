package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AuthDtos.ChangePasswordRequest;
import com.example.medremind.dto.AuthDtos.UpdateProfileRequest;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

/**
 * 账号资料与改密的规则测试。
 *
 * 这些分支用手工点页面很难覆盖全（改名冲突、头像白名单、当前密码错误……），
 * 而它们恰好是"看起来能用、实际悄悄失效"的高发区，所以用纯 Mockito 固定住。
 */
class AuthServiceTest {

    private UserRepository users;
    private PasswordEncoder encoder;
    private MedicationProfileService profiles;
    private AuthService service;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        encoder = mock(PasswordEncoder.class);
        profiles = mock(MedicationProfileService.class);
        // 头像存储用 mock：这里测的是"哪些取值该被放行/拒绝"，不该顺手往磁盘写文件。
        // mock 的 isUploaded 默认返回 false，因此预置编号之外的字符串仍会被拒绝。
        service = new AuthService(users, encoder, mock(JwtService.class), profiles,
            mock(AvatarStorageService.class), mock(PasswordResetService.class), mock(AccountDeletionService.class),
            mock(SmsCodeService.class), mock(WeChatService.class), mock(RealNameService.class),
            mock(AgeRegistrationService.class), mock(CryptoService.class), mock(AuditService.class),
            mock(PasswordAttemptLimiter.class));
    }

    private static User user(String username) {
        User user = new User("u-1", username, "hash", "旧昵称");
        user.addRole(new Role("USER", "普通用户"));
        return user;
    }

    /* -------------------------------- 资料修改 -------------------------------- */

    @Test
    void rejectsUsernameAlreadyTakenBySomeoneElse() {
        when(users.existsByUsername("taken")).thenReturn(true);

        BusinessException error = assertThrows(BusinessException.class,
            () -> service.updateProfile(user("demo"), new UpdateProfileRequest("新昵称", "taken", "MALE", null)));

        assertThat(error.getCode()).isEqualTo("USERNAME_EXISTS");
        assertThat(error.getStatus().value()).isEqualTo(409);
        // 冲突时不能落库
        verify(users, never()).updateProfile(anyString(), anyString(), anyString(), any(), anyString());
    }

    /**
     * 只改大小写（demo → Demo）不该被当成"名字被占用"：
     * MySQL 的 username 列大小写不敏感，existsByUsername 会命中自己这一行。
     */
    @Test
    void allowsCaseOnlyUsernameChangeWithoutFalseConflict() {
        User demo = user("demo");
        when(users.existsByUsername("Demo")).thenReturn(true);

        service.updateProfile(demo, new UpdateProfileRequest("新昵称", "Demo", "MALE", "a1"));

        // 没有去查重，直接按"同一个人"处理
        verify(users, never()).existsByUsername(anyString());
        verify(users).updateProfile("u-1", "新昵称", "Demo", "a1", "MALE");
    }

    @Test
    void rejectsAvatarOutsideTheWhitelist() {
        BusinessException error = assertThrows(BusinessException.class,
            () -> service.updateProfile(user("demo"), new UpdateProfileRequest("新昵称", "demo", "MALE", "javascript:alert(1)")));

        assertThat(error.getCode()).isEqualTo("INVALID_AVATAR");
    }

    /** 传空串表示"主动清空头像"，要落成 null，前端据此回退到昵称首字 */
    @Test
    void clearsAvatarWhenBlank() {
        service.updateProfile(user("demo"), new UpdateProfileRequest("新昵称", "demo", null, ""));

        verify(users).updateProfile("u-1", "新昵称", "demo", null, "UNSPECIFIED");
    }

    /* --------------------------------- 上传头像 -------------------------------- */

    /** 上传接口返回的站内路径必须能存进 avatar，否则用户传完图再点保存就被自己拒了 */
    @Test
    void acceptsUploadedAvatarPath() {
        AvatarStorageService avatars = mock(AvatarStorageService.class);
        when(avatars.isUploaded("/api/v1/avatars/abc.jpg")).thenReturn(true);
        AuthService withStorage = new AuthService(users, encoder,
            mock(JwtService.class), profiles, avatars, mock(PasswordResetService.class), mock(AccountDeletionService.class),
            mock(SmsCodeService.class), mock(WeChatService.class), mock(RealNameService.class),
            mock(AgeRegistrationService.class), mock(CryptoService.class), mock(AuditService.class),
            mock(PasswordAttemptLimiter.class));

        User owner = user("demo");
        // 上传接口已把图片路径写入当前账号；资料保存只能继续使用本人头像。
        org.springframework.test.util.ReflectionTestUtils.setField(owner, "avatar", "/api/v1/avatars/abc.jpg");
        withStorage.updateProfile(owner, new UpdateProfileRequest("新昵称", "demo", null, "/api/v1/avatars/abc.jpg"));

        verify(users).updateProfile("u-1", "新昵称", "demo", "/api/v1/avatars/abc.jpg", "UNSPECIFIED");
    }

    /** 先落文件再写库：写库必须拿到存储服务返回的路径，而不是客户端传的任何字符串 */
    @Test
    void uploadAvatarStoresFileThenWritesReturnedPath() {
        AvatarStorageService avatars = mock(AvatarStorageService.class);
        org.springframework.web.multipart.MultipartFile file = mock(org.springframework.web.multipart.MultipartFile.class);
        when(avatars.store(file)).thenReturn("/api/v1/avatars/new.jpg");
        AuthService withStorage = new AuthService(users, encoder,
            mock(JwtService.class), profiles, avatars, mock(PasswordResetService.class), mock(AccountDeletionService.class),
            mock(SmsCodeService.class), mock(WeChatService.class), mock(RealNameService.class),
            mock(AgeRegistrationService.class), mock(CryptoService.class), mock(AuditService.class),
            mock(PasswordAttemptLimiter.class));

        String avatar = withStorage.updateAvatar(user("demo"), file).avatar();

        assertThat(avatar).isEqualTo("/api/v1/avatars/new.jpg");
        verify(users).updateAvatar("u-1", "/api/v1/avatars/new.jpg");
    }

    /* --------------------------------- 修改密码 -------------------------------- */

    @Test
    void rejectsWrongCurrentPassword() {
        when(encoder.matches("wrong", "hash")).thenReturn(false);

        BusinessException error = assertThrows(BusinessException.class,
            () -> service.changePassword(user("demo"), new ChangePasswordRequest("wrong", "newpass123")));

        assertThat(error.getCode()).isEqualTo("PASSWORD_MISMATCH");
        verify(users, never()).updatePassword(anyString(), anyString());
    }

    @Test
    void rejectsSamePassword() {
        when(encoder.matches("samepass", "hash")).thenReturn(true);

        BusinessException error = assertThrows(BusinessException.class,
            () -> service.changePassword(user("demo"), new ChangePasswordRequest("samepass", "samepass")));

        assertThat(error.getCode()).isEqualTo("PASSWORD_UNCHANGED");
        verify(users, never()).updatePassword(anyString(), anyString());
    }

    @Test
    void storesNewPasswordHashOnSuccess() {
        when(encoder.matches("oldpass1", "hash")).thenReturn(true);
        when(encoder.encode("newpass12")).thenReturn("newhash");

        service.changePassword(user("demo"), new ChangePasswordRequest("oldpass1", "newpass12"));

        verify(users).updatePassword("u-1", "newhash");
    }
}
