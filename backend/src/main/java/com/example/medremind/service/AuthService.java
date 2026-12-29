package com.example.medremind.service;

import com.example.medremind.domain.*;
import com.example.medremind.dto.AuthDtos.*;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.*;
import com.example.medremind.security.JwtService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
public class AuthService {
    private final UserRepository users; private final PasswordEncoder encoder; private final JwtService jwt;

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

    /** 小程序账号体系（V37）：手机号验证码、微信登录、实名认证 */
    private final SmsCodeService smsCodes;
    private final WeChatService wechat;
    private final RealNameService realNames;
    private final PhoneAccountService phoneAccounts;
    private final CryptoService crypto;
    private final AuditService audit;
    /** 密码登录连续失败限制：挡住对同一手机号 / 管理员账号的在线穷举 */
    private final PasswordAttemptLimiter passwordAttempts;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt,
                       MedicationProfileService profileService, AvatarStorageService avatars,
                       PasswordResetService passwordResets, AccountDeletionService accountDeletion,
                       SmsCodeService smsCodes, WeChatService wechat, RealNameService realNames,
                       PhoneAccountService phoneAccounts, CryptoService crypto, AuditService audit,
                       PasswordAttemptLimiter passwordAttempts) {
        this.users = users; this.encoder = encoder; this.jwt = jwt;
        this.profileService = profileService;
        this.avatars = avatars;
        this.passwordResets = passwordResets;
        this.accountDeletion = accountDeletion;
        this.smsCodes = smsCodes;
        this.wechat = wechat;
        this.realNames = realNames;
        this.phoneAccounts = phoneAccounts;
        this.crypto = crypto;
        this.audit = audit;
        this.passwordAttempts = passwordAttempts;
    }

    public TokenResponse adminLogin(AdminLoginRequest req) {
        // 键里只放用户名（统一小写，贴合 MySQL 大小写不敏感的比较），不放密码
        String throttleKey = "admin:" + req.username().trim().toLowerCase(Locale.ROOT);
        passwordAttempts.checkNotLocked(throttleKey);
        User user = users.findByUsername(req.username())
            .filter(account -> account.getRoles().stream().anyMatch(role -> "ADMIN".equals(role.getCode())))
            .orElseThrow(() -> new BusinessException("ADMIN_LOGIN_REQUIRED", "请输入有效的管理员账号", HttpStatus.UNAUTHORIZED));
        return verifyPassword(user, req.password(), throttleKey);
    }

    public TokenResponse loginByPhonePassword(PhonePasswordLoginRequest req) {
        String phoneHash = crypto.lookupHash(PhoneNumbers.normalize(req.phone()));
        // 用手机号哈希做键：内存里不出现明文手机号，和库里 phone_hash 的隐私口径一致
        String throttleKey = "phone:" + phoneHash;
        passwordAttempts.checkNotLocked(throttleKey);
        User user = users.findByPhoneHash(phoneHash)
            .orElseThrow(() -> new BusinessException("ACCOUNT_NOT_FOUND", "该手机号未绑定账号，请检查手机号", HttpStatus.UNAUTHORIZED));
        requireVerifiedPhone(user);
        return verifyPassword(user, req.password(), throttleKey);
    }

    private static void requireVerifiedPhone(User user) {
        if (user.getPhone() == null || user.getPhone().isBlank()
            || user.getPhoneHash() == null || user.getPhoneHash().isBlank()) {
            throw new BusinessException("PHONE_NOT_VERIFIED", "此账号没有已验证手机号，请联系管理员处理",
                HttpStatus.CONFLICT);
        }
    }

    private TokenResponse verifyPassword(User user, String password, String throttleKey) {
        ensureActive(user);
        /*
         * 手机号开户的账号只有一段随机占位哈希，用户从不知道它。
         * 直接走到密码比对只会得到「密码错误」，让人以为是自己记错了；
         * 这里必须明确告诉他没有密码，并指到验证码登录与设置密码两条路。
         * 这种情况不是"输错密码"，不计入失败次数，也不受锁定影响。
         */
        if (!user.isPasswordSet())
            throw new BusinessException("PASSWORD_NOT_SET",
                "该账号尚未设置密码，请用手机号验证码登录，或在「我的 → 账号与安全」设置密码",
                HttpStatus.UNAUTHORIZED);
        // 2. 密码：账号已确认存在且可用，再比对密码
        if (!encoder.matches(password, user.getPasswordHash())) {
            // 连续输错达到上限时这里直接抛 LOGIN_LOCKED（429），不再返回普通的密码错误
            passwordAttempts.recordFailure(throttleKey);
            throw new BusinessException("PASSWORD_MISMATCH", "密码错误，请重新输入", HttpStatus.UNAUTHORIZED);
        }
        // 成功即清零：之前偶尔输错不会累计到下一次
        passwordAttempts.recordSuccess(throttleKey);
        return token(user);
    }

    /**
     * 小程序登录态快照。
     *
     * 先让实名服务推进一次"到点的 PENDING"，再组装响应：
     * 演示环境里认证中会在 3 秒后自动通过，若只在实名页轮询，
     * 用户在资料页看到的会一直是"审核中"，直到他下次点进实名页。
     */
    @Transactional
    public CurrentUserResponse current(User user) {
        realNames.status(user);
        return snapshot(user);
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

        return snapshot(user, username, displayName, avatar, gender);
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

        return snapshot(user, user.getUsername(), user.getDisplayName(), avatar, user.getGender());
    }

    @Transactional
    public CurrentUserResponse updateAvatarPreset(User user, UpdateAvatarRequest req) {
        String avatar = "DEFAULT".equals(req.avatar()) ? null : req.avatar();
        if (avatar != null && !AVATARS.contains(avatar)) {
            throw new BusinessException("INVALID_AVATAR", "请选择有效的预置头像", HttpStatus.BAD_REQUEST);
        }
        users.updateAvatar(user.getId(), avatar);
        if (!Objects.equals(user.getAvatar(), avatar)) avatars.deleteUploaded(user.getAvatar());
        return snapshot(user, user.getUsername(), user.getDisplayName(), avatar, user.getGender());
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
        // 旧版管理员重置曾漏写 password_set。此类账号经短信登录后也必须验证临时密码。
        if (!user.isPasswordSet() && !user.isMustChangePassword())
            throw new BusinessException("PASSWORD_NOT_SET",
                "账号尚未设置密码，请先在「账号与安全」设置密码", HttpStatus.BAD_REQUEST);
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

    /* ---------------- 手机号账号：首次设置密码 ---------------- */

    /**
     * 给当前账号的绑定手机号发送「设置密码」验证码。
     *
     * 刻意不接收客户端传来的手机号：
     * 1) 号码只从账号里取，这个接口就不能被拿来给任意号码发短信；
     * 2) 客户端手里只有脱敏号码（139****0001），本来也拼不出明文。
     */
    @Transactional
    public SmsSendResponse sendPasswordCode(User user) {
        requirePasswordNotSet(user);
        return smsCodes.send(boundPhone(user), "SET_PASSWORD");
    }

    /**
     * 手机号账号首次设置密码。
     *
     * 没有「当前密码」可验（库里是随机占位哈希），所以改验绑定手机号的短信验证码：
     * 证明这个账号绑定的号码仍在本手上，而不是只凭一个可能被别人拿到的登录态
     * 就把账号密码定下来。
     *
     * 设置成功后 passwordSet=true，用户即可用「用户名 + 新密码」登录；
     * sessionVersion 会 +1，旧令牌按既定策略失效，前端应引导重新登录。
     */
    @Transactional
    public void setPassword(User user, SetPasswordRequest req) {
        requirePasswordNotSet(user);
        smsCodes.verifyAndConsume(boundPhone(user), "SET_PASSWORD", req.code());
        users.updatePassword(user.getId(), encoder.encode(req.newPassword()));
        passwordResets.resolve(user.getId(), user.getId());
        audit.record(user, "USER_PASSWORD_SET", "用户账号", user.getId(), "SUCCESS",
            Map.of("detail", "短信验证码验证后首次设置登录密码"));
    }

    private void requirePasswordNotSet(User user) {
        if (user.isPasswordSet())
            throw new BusinessException("PASSWORD_ALREADY_SET",
                "账号已设置密码，请直接使用「修改密码」", HttpStatus.CONFLICT);
    }

    /** 账号绑定的明文手机号；只有服务端能解出来，接口从不回传 */
    private String boundPhone(User user) {
        if (user.getPhone() == null || user.getPhone().isBlank())
            throw new BusinessException("PHONE_NOT_BOUND",
                "账号未绑定手机号，无法通过短信验证身份", HttpStatus.CONFLICT);
        return crypto.decrypt(user.getPhone());
    }

    /**
     * 本人注销账号：同样是直接删除，而不是留一条"已停用"。
     *
     * 与管理员的注销走同一个 AccountDeletionService：如果这里保留软删除，
     * 用户自己注销后想用原用户名重新注册会被"用户名已存在"挡住，
     * 而他在系统里已经什么都看不到了——这正是管理员注销要改成删除的原因。
     */
    /** 注销预检：返回未解除照护关系、阻断项与是否可注销；实际注销仍由后端再次校验 */
    @Transactional(readOnly = true)
    public java.util.Map<String, Object> accountClosure(User user) {
        return accountDeletion.closurePreflight(user);
    }

    @Transactional
    public void closeAccount(User user, CloseAccountRequest req) {
        if (!user.isPasswordSet())
            throw new BusinessException("PASSWORD_NOT_SET",
                "账号尚未设置密码，无法验证身份；请先在「账号与安全」设置密码", HttpStatus.BAD_REQUEST);
        if (!encoder.matches(req.currentPassword(), user.getPasswordHash())) {
            throw new BusinessException("PASSWORD_MISMATCH", "当前密码不正确", HttpStatus.BAD_REQUEST);
        }
        passwordResets.resolve(user.getId(), user.getId());
        accountDeletion.deleteAccount(user);
    }

    /* ======================================================================
     * 小程序账号体系：手机号 + 短信验证码、微信授权登录、实名认证
     * ====================================================================== */

    /** 发送验证码。响应不区分"号码是否已注册"，避免被用来枚举用户 */
    public SmsSendResponse sendSmsCode(SmsSendRequest req) {
        return smsCodes.send(req.phone(), req.scene());
    }

    /**
     * 手机号 + 验证码登录：号码不存在时自动创建账号。
     *
     * 并发首登：两个请求同时用同一个新号码登录时，都可能在查库时看不到账号，
     * 于是都去开户；唯一键 phone_hash 只允许一个成功，另一个在这里捕获冲突后
     * 重新按号码查回已创建的账号，最终两个请求登录到同一个用户。
     */
    public TokenResponse loginBySms(PhoneLoginRequest req) {
        String phone = PhoneNumbers.normalize(req.phone());
        smsCodes.verifyAndConsume(phone, "LOGIN", req.code());

        String phoneHash = crypto.lookupHash(phone);
        Optional<User> existing = users.findByPhoneHash(phoneHash);
        if (existing.isPresent()) {
            User user = existing.get();
            ensureActive(user);
            requireVerifiedPhone(user);
            return token(user, false, true);
        }

        User created;
        try {
            created = phoneAccounts.provision(phone, req.displayName());
        } catch (DataIntegrityViolationException race) {
            created = users.findByPhoneHash(phoneHash)
                .orElseThrow(() -> new IllegalStateException("并发开户后未能按手机号找到账号", race));
            ensureActive(created);
            requireVerifiedPhone(created);
            return token(created, false, true);
        }
        return token(created, true, true);
    }

    /**
     * 手机号注册：与登录分开，已注册时明确提示去登录，而不是静默登进老账号。
     * 这样用户不会误以为"注册成功"却进了别人的/自己的旧账号。
     */
    @Transactional
    public TokenResponse registerBySms(PhoneRegisterRequest req) {
        String phone = PhoneNumbers.normalize(req.phone());
        smsCodes.verifyAndConsume(phone, "REGISTER", req.code());

        String phoneHash = crypto.lookupHash(phone);
        if (users.existsByPhoneHash(phoneHash)) {
            throw new BusinessException("PHONE_ALREADY_REGISTERED", "该手机号已注册，请直接登录", HttpStatus.CONFLICT);
        }
        try {
            return token(phoneAccounts.provision(phone, req.displayName()), true, true);
        } catch (DataIntegrityViolationException race) {
            throw new BusinessException("PHONE_ALREADY_REGISTERED", "该手机号已注册，请直接登录", HttpStatus.CONFLICT);
        }
    }

    /**
     * 微信登录。
     *
     * 已绑定手机号：直接签发登录令牌；
     * 未绑定：返回 10 分钟有效的 bindTicket，前端拿着它去走短信绑定，
     * 客户端全程拿不到 openid，也就无法伪造"我要绑定某个 openid"。
     */
    public WechatLoginResponse wechatLogin(WechatLoginRequest req) {
        WeChatService.Session session = wechat.code2session(req.code(), req.deviceId());
        Optional<User> existing = users.findByWechatOpenid(session.openid());
        if (existing.isPresent()) {
            User user = existing.get();
            ensureActive(user);
            if (user.getPhone() == null || user.getPhone().isBlank()
                || user.getPhoneHash() == null || user.getPhoneHash().isBlank()) {
                throw new BusinessException("WECHAT_LEGACY_ACCOUNT",
                    "此微信关联的旧账号没有验证手机号。请用短信登录或联系管理员处理原绑定。",
                    HttpStatus.CONFLICT);
            }
            return new WechatLoginResponse(true, null, 0, token(user, false), session.mock());
        }
        String ticket = jwt.createWechatBindTicket(session.openid(), session.unionid());
        return new WechatLoginResponse(false, ticket, jwt.getBindTicketSeconds(), null, session.mock());
    }

    /**
     * 微信登录后绑定手机号。
     *
     * 分两种情况：
     * - 手机号已有账号：把 openid 绑上去（该号已绑其它微信则拒绝），本次登录进这个账号；
     * - 手机号没有账号：直接创建一个带 openid 的手机号账号。
     *
     * 换绑语义：用户先在"我的"里解绑，再用新微信登录绑定；同一手机号不允许
     * 直接覆盖已有 openid，否则拿到手机号+验证码就能把别人的微信挤掉。
     */
    @Transactional
    public TokenResponse bindWechatPhone(WechatBindPhoneRequest req) {
        JwtService.BindTicket ticket = parseBindTicket(req.bindTicket());
        String phone = PhoneNumbers.normalize(req.phone());
        smsCodes.verifyAndConsume(phone, "BIND", req.code());

        String phoneHash = crypto.lookupHash(phone);
        Optional<User> existing = users.findByPhoneHash(phoneHash);
        if (existing.isPresent()) return bindExisting(existing.get(), ticket);

        ensureOpenidNotBoundElsewhere(ticket.openid(), null);
        User created;
        try {
            created = phoneAccounts.provisionWithWechat(phone, req.displayName(), ticket.openid(), ticket.unionid());
        } catch (DataIntegrityViolationException race) {
            ensureOpenidNotBoundElsewhere(ticket.openid(), null);
            return bindExisting(users.findByPhoneHash(phoneHash).orElseThrow(() -> race), ticket);
        }
        return token(created, true, true);
    }

    private TokenResponse bindExisting(User user, JwtService.BindTicket ticket) {
        ensureActive(user);
        requireVerifiedPhone(user);
        linkWechat(user, ticket.openid(), ticket.unionid());
        return token(user, false, true);
    }

    public SmsSendResponse sendWechatAccountCode(User user) {
        requireVerifiedPhone(user);
        if (user.getWechatOpenid() != null && !user.getWechatOpenid().isBlank()) {
            throw new BusinessException("WECHAT_ALREADY_BOUND", "当前账号已绑定微信", HttpStatus.CONFLICT);
        }
        return smsCodes.sendForWechatAccount(boundPhone(user), user.getId());
    }

    /**
     * 登录态决定归属。核对微信身份后锁定当前账号，串行处理同一账号的绑定请求。
     */
    @Transactional
    public WechatAccountLinkResponse linkCurrentWechat(User principal, boolean recentPhoneVerification,
                                                       WechatAccountLinkRequest req) {
        requireVerifiedPhone(principal);
        if (!recentPhoneVerification && req.smsCode() == null) {
            // 已绑定账号也要换取 OpenID，以区分安全重试和尝试换绑。
            if (principal.getWechatOpenid() == null || principal.getWechatOpenid().isBlank()) {
                throw phoneVerificationRequired();
            }
        }
        WeChatService.Session identity = wechat.code2session(req.code(), req.deviceId());
        User account = users.lockForWechatLink(principal.getId())
            .filter(user -> "ACTIVE".equals(user.getStatus()) && user.getClosedAt() == null
                && user.getSessionVersion() == principal.getSessionVersion()
                && java.util.Objects.equals(user.getPhoneHash(), principal.getPhoneHash()))
            .orElseThrow(() -> new BusinessException("UNAUTHORIZED", "登录已过期，请重新登录后再绑定",
                HttpStatus.UNAUTHORIZED));
        requireVerifiedPhone(account);
        String bound = account.getWechatOpenid();
        if (identity.openid().equals(bound)) return new WechatAccountLinkResponse(true, account.getPhoneMasked());
        if (bound != null && !bound.isBlank()) throw accountAlreadyBound();
        ensureOpenidNotBoundElsewhere(identity.openid(), account.getId());
        if (!recentPhoneVerification) {
            if (req.smsCode() == null) throw phoneVerificationRequired();
            smsCodes.verifyForWechatAccount(boundPhone(account), req.smsCode(), account.getId());
        }
        linkWechat(account, identity.openid(), identity.unionid());
        audit.record(account, "WECHAT_BIND", "USER", account.getId(), "SUCCESS", Map.of());
        return new WechatAccountLinkResponse(true, account.getPhoneMasked());
    }

    private static BusinessException phoneVerificationRequired() {
        return new BusinessException("WECHAT_PHONE_VERIFICATION_REQUIRED", "请先验证当前账号绑定的手机号",
            HttpStatus.CONFLICT);
    }

    private static BusinessException accountAlreadyBound() {
        return new BusinessException("PHONE_BOUND_TO_OTHER_WECHAT", "当前账号已绑定另一个微信",
            HttpStatus.CONFLICT);
    }

    private void linkWechat(User user, String openid, String unionid) {
        String bound = user.getWechatOpenid();
        if (openid.equals(bound)) return;
        if (bound != null && !bound.isBlank()) throw accountAlreadyBound();
        ensureOpenidNotBoundElsewhere(openid, user.getId());
        try {
            if (users.updateWechat(user.getId(), openid, unionid) != 1) {
                throw new BusinessException("PHONE_BOUND_TO_OTHER_WECHAT", "账号绑定状态已变化，请重试", HttpStatus.CONFLICT);
            }
        } catch (DataIntegrityViolationException race) {
            throw new BusinessException("WECHAT_BOUND_TO_OTHER_PHONE",
                "该微信已绑定其他账号，请检查当前微信", HttpStatus.CONFLICT);
        }
        user.setWechatOpenid(openid);
        user.setWechatUnionid(unionid);
    }

    /**
     * 解绑前给当前账号绑定手机号发送短信验证码。
     *
     * 与绑定共用同一套手机号验证思路，但场景独立（WECHAT_UNBIND）：
     * 绑定时收到的码不能拿去解绑，反之亦然。未绑定微信时拒绝发码，
     * 避免对一次注定失败的操作发短信。
     */
    @Transactional
    public SmsSendResponse sendWechatUnbindCode(User user) {
        requireVerifiedPhone(user);
        if (user.getWechatOpenid() == null || user.getWechatOpenid().isBlank()) {
            throw wechatNotBound();
        }
        return smsCodes.sendForWechatUnbind(boundPhone(user), user.getId());
    }

    /**
     * 解绑微信：验短信码 → 加行锁复核 → 清空 openid。
     *
     * 三重校验，缺一不可：
     * 1. 已验证手机号——解绑后微信登录不再关联本账号，手机号是唯一兜底登录方式；
     * 2. 短信验证码——证明手机号仍在本手上，仅凭登录态不足以解绑；
     * 3. 行锁复核——串行化同一账号的绑定/解绑，防止并发下验证码被重复消费、
     *    或"查到已绑定→被别人解绑→仍写一次清空"造成状态与审计错乱。
     *
     * 未绑定视为冲突而非静默成功，让前端给出"当前账号未绑定微信"的明确提示，
     * 重复点击解绑也能得到一致反馈，而不是一次成功一次没反应。
     */
    @Transactional
    public void unbindWechat(User principal, WechatUnbindRequest req) {
        requireVerifiedPhone(principal);
        User account = users.lockForWechatLink(principal.getId())
            .filter(user -> "ACTIVE".equals(user.getStatus()) && user.getClosedAt() == null
                && user.getSessionVersion() == principal.getSessionVersion()
                && java.util.Objects.equals(user.getPhoneHash(), principal.getPhoneHash()))
            .orElseThrow(() -> new BusinessException("UNAUTHORIZED", "登录已过期，请重新登录后再解绑",
                HttpStatus.UNAUTHORIZED));
        requireVerifiedPhone(account);
        if (account.getWechatOpenid() == null || account.getWechatOpenid().isBlank()) {
            throw wechatNotBound();
        }
        smsCodes.verifyForWechatUnbind(boundPhone(account), req.smsCode(), account.getId());
        if (users.clearWechat(account.getId()) != 1) {
            throw new BusinessException("WECHAT_UNBIND_CONFLICT", "绑定状态已变化，请刷新后重试",
                HttpStatus.CONFLICT);
        }
        account.setWechatOpenid(null);
        account.setWechatUnionid(null);
        audit.record(account, "WECHAT_UNBIND", "USER", account.getId(), "SUCCESS", Map.of());
    }

    private static BusinessException wechatNotBound() {
        return new BusinessException("WECHAT_NOT_BOUND", "当前账号未绑定微信，无需解绑", HttpStatus.CONFLICT);
    }

    /** 实名认证状态（读取时推进到点的 PENDING） */
    public RealNameStatusResponse realNameStatus(User user) {
        return realNames.status(user);
    }

    /** 提交实名认证：姓名/证件号只用于核验，明文不落日志、不回传前端 */
    public RealNameStatusResponse submitRealName(User user, RealNameSubmitRequest req) {
        return realNames.submit(user, req);
    }

    /* ------------------------------ 内部方法 ------------------------------ */

    private void ensureOpenidNotBoundElsewhere(String openid, String currentUserId) {
        users.findByWechatOpenid(openid)
            .filter(other -> currentUserId == null || !other.getId().equals(currentUserId))
            .ifPresent(other -> {
                throw new BusinessException("WECHAT_BOUND_TO_OTHER_PHONE",
                    "该微信已绑定其他账号，请检查当前微信", HttpStatus.CONFLICT);
            });
    }

    private JwtService.BindTicket parseBindTicket(String ticket) {
        try {
            return jwt.parseWechatBindTicket(ticket);
        } catch (Exception e) {
            throw new BusinessException("WECHAT_BIND_EXPIRED",
                "微信绑定凭证已失效，请重新微信登录", HttpStatus.UNAUTHORIZED);
        }
    }

    private static void ensureActive(User user) {
        if (user.getClosedAt() != null)
            throw new BusinessException("ACCOUNT_CLOSED", "该账号已注销，无法登录", HttpStatus.UNAUTHORIZED);
        if ("SUSPENDED".equals(user.getStatus()))
            throw new BusinessException("ACCOUNT_BANNED", "该账号已被封禁，请联系管理员", HttpStatus.UNAUTHORIZED);
        if (!"ACTIVE".equals(user.getStatus()))
            throw new BusinessException("ACCOUNT_DISABLED", "该账号已被停用，请联系管理员", HttpStatus.UNAUTHORIZED);
    }

    private CurrentUserResponse snapshot(User user) {
        return snapshot(user, user.getUsername(), user.getDisplayName(), user.getAvatar(), user.getGender());
    }

    private CurrentUserResponse snapshot(User user, String username, String displayName,
                                         String avatar, String gender) {
        return new CurrentUserResponse(user.getId(), username, displayName, roleCodes(user),
            profileService.resolveCurrentProfileId(user), avatar, gender, user.isMustChangePassword(),
            user.getPhoneMasked(),
            user.getRealNameStatus() == null ? "UNVERIFIED" : user.getRealNameStatus(),
            user.getRealNameMasked(), user.getIdCardMasked(),
            user.getWechatOpenid() != null && !user.getWechatOpenid().isBlank(),
            user.isPasswordSet());
    }

    private TokenResponse token(User user) {
        return token(user, false);
    }

    private TokenResponse token(User user, boolean newUser) {
        return token(user, newUser, false);
    }

    private TokenResponse token(User user, boolean newUser, boolean phoneVerified) {
        String accessToken = phoneVerified ? jwt.createAfterPhoneVerification(user) : jwt.create(user);
        return new TokenResponse(accessToken, "Bearer", jwt.getExpirationSeconds(), user.getId(),
            user.getDisplayName(), user.getUsername(), roleCodes(user), profileService.resolveCurrentProfileId(user),
            user.getAvatar(), user.getGender(), user.isMustChangePassword(), newUser, user.getPhoneMasked(),
            user.getRealNameStatus() == null ? "UNVERIFIED" : user.getRealNameStatus());
    }

    private static List<String> roleCodes(User user) {
        return user.getRoles().stream().map(Role::getCode).sorted().toList();
    }
}
