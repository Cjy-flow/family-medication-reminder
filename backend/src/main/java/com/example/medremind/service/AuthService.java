package com.example.medremind.service;

import com.example.medremind.domain.*;
import com.example.medremind.dto.AuthDtos.*;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.*;
import com.example.medremind.security.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {
    private final UserRepository users; private final RoleRepository roles; private final PasswordEncoder encoder; private final JwtService jwt;

    /**
     * 前端预置头像编号，与 frontend/src/utils/avatar.js 的 AVATAR_PRESETS 一一对应。
     *
     * 只收这几个值、不接受任意字符串：这一列最终会被前端拿去拼样式，
     * 放开等于允许客户端往页面的 style 里塞任意内容。
     */
    private static final Set<String> AVATARS = Set.of("a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8");

    /**
     * 依赖档案服务来解析"当前档案"，而不是在这里自己写一遍可访问性判断。
     *
     * 可访问规则（本人 / 主要联系人 / 家庭照护授权）只有一处实现。
     * 若在认证层再写一份，两边迟早会漂开——那类 bug 的表现是
     * "列表里看不到的档案，却被设成了当前档案"，而且不会报任何错。
     * 依赖方向是单向的（档案服务不反向依赖认证），不存在循环。
     */
    private final MedicationProfileService profileService;

    /** 头像图片的落盘与清理，见 AvatarStorageService */
    private final AvatarStorageService avatars;

    /**
     * 忘记密码申请：用户自己改好密码时，要顺手把待处理申请关掉。
     *
     * 否则会出现这种尴尬：用户提交申请后又想起来了，改完密码正常使用，
     * 管理员下次打开后台照样看到"他在等重置"，于是把他的密码重置掉——
     * 用户下一次登录就拿着一串谁也没告诉过他的临时密码。
     */
    private final PasswordResetService passwordResets;

    /** 账号注销：按外键依赖顺序清理数据，见 AccountDeletionService */
    private final AccountDeletionService accountDeletion;

    public AuthService(UserRepository users, RoleRepository roles, PasswordEncoder encoder, JwtService jwt,
                       MedicationProfileService profileService, AvatarStorageService avatars,
                       PasswordResetService passwordResets, AccountDeletionService accountDeletion) {
        this.users = users; this.roles = roles; this.encoder = encoder; this.jwt = jwt;
        this.profileService = profileService;
        this.avatars = avatars;
        this.passwordResets = passwordResets;
        this.accountDeletion = accountDeletion;
    }

    @Transactional public TokenResponse register(RegisterRequest req) {
        if (users.existsByUsername(req.username())) throw new BusinessException("USERNAME_EXISTS", "用户名已存在", HttpStatus.CONFLICT);
        Role userRole = roles.findById("USER").orElseThrow(() -> new IllegalStateException("基础角色未初始化"));
        User user = new User(UUID.randomUUID().toString(), req.username(), encoder.encode(req.password()), req.displayName()); user.addRole(userRole); users.save(user);
        return token(user);
    }
    /**
     * 登录校验顺序：先查账号，再验密码，两类的错误码与文案都不同。
     *
     * 前端（api/request.js）会把响应里的 message 直接回显给用户，
     * 所以这里的措辞就是用户最终看到的提示——必须能区分"账号不对"和"密码不对"，
     * 否则用户只能反复猜是哪个填错了。
     *
     * 代价是等于承认了"该用户名是否存在"（可被用来枚举用户名）。
     * 本系统是家庭自用原型，让人一眼看懂错在哪比防枚举更重要，所以刻意这样取舍。
     */
    public TokenResponse login(LoginRequest req) {
        // 1. 账号：不存在、或存在但已停用，都算"账号错误"
        User user = users.findByUsername(req.username())
            .orElseThrow(() -> new BusinessException("ACCOUNT_NOT_FOUND", "账号不存在，请检查用户名是否正确", HttpStatus.UNAUTHORIZED));
        if (user.getClosedAt() != null)
            throw new BusinessException("ACCOUNT_CLOSED", "该账号已注销，无法登录", HttpStatus.UNAUTHORIZED);
        if ("SUSPENDED".equals(user.getStatus()))
            throw new BusinessException("ACCOUNT_BANNED", "该账号已被封禁，请联系管理员", HttpStatus.UNAUTHORIZED);
        if (!"ACTIVE".equals(user.getStatus()))
            throw new BusinessException("ACCOUNT_DISABLED", "该账号已被停用，请联系管理员", HttpStatus.UNAUTHORIZED);
        // 2. 密码：账号已确认存在且可用，再比对密码
        if (!encoder.matches(req.password(), user.getPasswordHash()))
            throw new BusinessException("PASSWORD_MISMATCH", "密码错误，请重新输入", HttpStatus.UNAUTHORIZED);
        return token(user);
    }
    public CurrentUserResponse current(User user) {
        return new CurrentUserResponse(user.getId(), user.getUsername(), user.getDisplayName(),
            roleCodes(user), profileService.resolveCurrentProfileId(user), user.getAvatar(), user.getGender(),
            user.isMustChangePassword());
    }

    /**
     * 修改个人资料。
     *
     * 改名必须先查重再写库：username 上有唯一索引，等 flush 时抛 DataIntegrityViolation，
     * 用户只会看到一句笼统的"服务器错误"，根本不知道是名字被占了。
     *
     * 同时按 id 比较"是否真的改名"：MySQL 这边的 username 列是大小写不敏感的，
     * 若用户只是把 demo 改成 Demo，existsByUsername 会命中自己，误报"已被占用"。
     */
    @Transactional
    public CurrentUserResponse updateProfile(User user, UpdateProfileRequest req) {
        String displayName = req.displayName().trim();
        String username = req.username().trim();

        if (!username.equalsIgnoreCase(user.getUsername()) && users.existsByUsername(username)) {
            throw new BusinessException("USERNAME_EXISTS", "该用户名已被占用，换一个试试", HttpStatus.CONFLICT);
        }

        // null = 这次不改；空串 = 主动清空（头像回到"昵称首字"）
        String avatar = req.avatar() == null ? user.getAvatar() : (req.avatar().isBlank() ? null : req.avatar());
        /*
         * 头像只有两种合法来源：预置编号（a1..a8），或本站上传接口生成的那条路径。
         *
         * 不能因为"支持上传"就放宽成任意字符串：这个值会被前端拿去拼 <img src> 与 style，
         * 放开等于允许客户端把 javascript: 之类的伪协议写进别人打开的资料页。
         * 认前缀而不是只认长度，保证写进去的一定是本服务自己发出去的地址。
         */
        if (avatar != null && !AVATARS.contains(avatar) && !avatars.isUploaded(avatar)) {
            throw new BusinessException("INVALID_AVATAR", "头像取值不合法", HttpStatus.BAD_REQUEST);
        }
        if (avatars.isUploaded(avatar) && !Objects.equals(avatar, user.getAvatar())) {
            throw new BusinessException("INVALID_AVATAR", "不能使用其他账号的头像图片，请自行上传", HttpStatus.BAD_REQUEST);
        }
        String gender = req.gender() == null || req.gender().isBlank() ? user.getGender() : req.gender();

        String previousAvatar = user.getAvatar();
        users.updateProfile(user.getId(), displayName, username, avatar, gender);

        /*
         * 从"上传的图片"换成预置头像、或清空头像时，把旧文件删掉。
         * 没有这一步的话，用户每换回一次预设就在磁盘上留下一个再也不会被引用的文件，
         * 而清理这类文件没有任何其他时机可做——它们已经不在任何人的资料里了。
         */
        if (!Objects.equals(previousAvatar, avatar)) avatars.deleteUploaded(previousAvatar);

        return new CurrentUserResponse(user.getId(), username, displayName, roleCodes(user),
            profileService.resolveCurrentProfileId(user), avatar, gender, user.isMustChangePassword());
    }

    /**
     * 上传并立刻换上新的头像图片。
     *
     * 先落文件再写库：写库失败时最多多一张没人引用的图片（会被下一次上传覆盖清理），
     * 反过来先写库再落文件则会出现"资料指向一张不存在的图"——页面上一片空白，
     * 而且没有任何地方能解释它为什么空。
     */
    @Transactional
    public CurrentUserResponse updateAvatar(User user, MultipartFile file) {
        String previous = user.getAvatar();
        String avatar = avatars.store(file);
        users.updateAvatar(user.getId(), avatar);
        avatars.deleteUploaded(previous);

        return new CurrentUserResponse(user.getId(), user.getUsername(), user.getDisplayName(), roleCodes(user),
            profileService.resolveCurrentProfileId(user), avatar, user.getGender(), user.isMustChangePassword());
    }

    @Transactional
    public CurrentUserResponse updateAvatarPreset(User user, UpdateAvatarRequest req) {
        String avatar = "DEFAULT".equals(req.avatar()) ? null : req.avatar();
        if (avatar != null && !AVATARS.contains(avatar)) {
            throw new BusinessException("INVALID_AVATAR", "请选择有效的预置头像", HttpStatus.BAD_REQUEST);
        }
        users.updateAvatar(user.getId(), avatar);
        if (!Objects.equals(user.getAvatar(), avatar)) avatars.deleteUploaded(user.getAvatar());
        return new CurrentUserResponse(user.getId(), user.getUsername(), user.getDisplayName(), roleCodes(user),
            profileService.resolveCurrentProfileId(user), avatar, user.getGender(), user.isMustChangePassword());
    }

    /**
     * 修改密码：先验当前密码，再落新哈希。
     *
     * 这里同时清掉"必须改密"标记——用户自己换过密码之后，管理员代设的初始密码就作废了。
     * 清标记放在写密码的同一条 UPDATE 里（见 UserRepository.updatePassword），
     * 两者分开提交会出现"密码换了、标记还在"，表现为改完密码又被拦回改密页。
     */
    @Transactional
    public void changePassword(User user, ChangePasswordRequest req) {
        if (!encoder.matches(req.currentPassword(), user.getPasswordHash())) {
            throw new BusinessException("PASSWORD_MISMATCH", "当前密码不正确", HttpStatus.BAD_REQUEST);
        }
        if (req.currentPassword().equals(req.newPassword())) {
            throw new BusinessException("PASSWORD_UNCHANGED", "新密码不能与当前密码相同", HttpStatus.BAD_REQUEST);
        }
        users.updatePassword(user.getId(), encoder.encode(req.newPassword()));
        // 自己已经改好了，登录页那条"请帮我重置"的申请不必再让管理员处理
        passwordResets.resolve(user.getId(), user.getId());
    }

    /**
     * 本人注销账号：同样是直接删除，而不是留一条"已停用"。
     *
     * 与管理员的注销走同一个 AccountDeletionService：如果这里保留软删除，
     * 用户自己注销后想用原用户名重新注册会被"用户名已存在"挡住，
     * 而他在系统里已经什么都看不到了——这正是管理员注销要改成删除的原因。
     */
    @Transactional
    public void closeAccount(User user, CloseAccountRequest req) {
        if (!encoder.matches(req.currentPassword(), user.getPasswordHash())) {
            throw new BusinessException("PASSWORD_MISMATCH", "当前密码不正确", HttpStatus.BAD_REQUEST);
        }
        passwordResets.resolve(user.getId(), user.getId());
        accountDeletion.deleteAccount(user);
    }

    private TokenResponse token(User user) {
        return new TokenResponse(jwt.create(user), "Bearer", jwt.getExpirationSeconds(), user.getId(),
            user.getDisplayName(), user.getUsername(), roleCodes(user), profileService.resolveCurrentProfileId(user),
            user.getAvatar(), user.getGender(), user.isMustChangePassword());
    }
    private static List<String> roleCodes(User user) {
        return user.getRoles().stream().map(Role::getCode).sorted().toList();
    }
}
