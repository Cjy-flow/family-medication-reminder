package com.example.medremind.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "users")
public class User {
    @Id
    @Column(columnDefinition = "char(36)")
    private String id;
    @Column(nullable = false, unique = true) private String username;
    @Column(name = "password_hash", nullable = false) private String passwordHash;

    /**
     * 账号是否有一份「本人知道」的密码。
     *
     * 手机号验证码开户时也会写 password_hash，但内容是随机 UUID 的 BCrypt——
     * 它的作用是让密码登录必然失败，而不是给用户一份密码。仅凭哈希无法区分这两种情况，
     * 所以单独存一列：true 才能走密码登录与「修改密码」，false 只能走验证码，
     * 并允许在验证手机号后「设置密码」。
     *
     * 默认 true 覆盖用户名注册与管理员创建；手机号开户在 PhoneAccountService 里显式置 false。
     */
    @Column(name = "password_set", nullable = false) private boolean passwordSet = true;
    @Column(name = "display_name", nullable = false) private String displayName;
    @Column(nullable = false) private String status = "ACTIVE";

    /**
     * 头像取值有三种：预置编号（a1..a8）、上传图片的站内路径（/api/v1/avatars/…）、或空。
     * 为空表示用户没选过，前端回退到"昵称首字"。
     *
     * 仍然不存图片本体：文件落在磁盘（见 AvatarStorageService），这里只留一行路径，
     * 否则每次读账号资料都要顺带把几万字节的图搬进内存。
     */
    @Column(name = "avatar") private String avatar;

    /** MALE / FEMALE / OTHER / UNSPECIFIED。默认必须是"未说明"，不能替用户预设 */
    @Column(nullable = false) private String gender = "UNSPECIFIED";

    /**
     * 当前选中的用药档案。可空——账号可能还没有任何档案。
     * 这里只做"存下来"这件事，能不能访问由 MedicationProfileService 每次重新判定，
     * 不把权限结论缓存进这一列。
     */
    @Column(name = "current_profile_id", columnDefinition = "char(36)")
    private String currentProfileId;

    /**
     * 密码是管理员代设的（重置成临时密码），本人还没换过。
     *
     * 为 true 时后端会拦下除「读自己资料 / 改密码 / 退出」以外的所有请求，
     * 前端据此把登录后的第一屏强制跳到改密页——两边都做，是因为
     * 只靠前端会被"直接调接口"绕过，只靠后端则用户对着一片报错不知道要做什么。
     */
    @Column(name = "must_change_password", nullable = false) private boolean mustChangePassword;

    @Column(name = "session_version", nullable = false) private long sessionVersion;
    public long getSessionVersion() { return sessionVersion; }
    @Column(name = "closed_at") private LocalDateTime closedAt;
    public LocalDateTime getClosedAt() { return closedAt; }

    @Column(name = "is_test_account", nullable = false) private boolean testAccount;
    public boolean isTestAccount() { return testAccount; }
    public void setTestAccount(boolean testAccount) { this.testAccount = testAccount; }

    /*
     * ---------- 小程序手机号 / 微信 / 实名认证（V37） ----------
     *
     * 手机号与身份证号不存明文：phone / id_card_no 是 AES-256-GCM 密文，
     * phone_hash / id_card_hash 是 HMAC-SHA256 查找列，只用于唯一约束与等值查询。
     * 页面展示一律用 *_masked，接口从不回传明文。
     */
    @Column(name = "phone") private String phone;
    @Column(name = "phone_hash", unique = true, length = 64) private String phoneHash;
    @Column(name = "phone_masked", length = 32) private String phoneMasked;
    @Column(name = "wechat_openid", unique = true, length = 64) private String wechatOpenid;
    @Column(name = "wechat_unionid", length = 64) private String wechatUnionid;

    /** UNVERIFIED（未认证）/ PENDING（认证中）/ VERIFIED（已认证）/ FAILED（认证失败可重提） */
    @Column(name = "real_name_status", nullable = false, length = 16) private String realNameStatus = "UNVERIFIED";
    @Column(name = "real_name") private String realName;
    @Column(name = "real_name_masked", length = 32) private String realNameMasked;
    @Column(name = "id_card_no") private String idCardNo;
    @Column(name = "id_card_masked", length = 32) private String idCardMasked;
    @Column(name = "id_card_hash", unique = true, length = 64) private String idCardHash;
    @Column(name = "real_name_verified_at") private LocalDateTime realNameVerifiedAt;
    @Column(name = "real_name_pending_until") private LocalDateTime realNamePendingUntil;
    @Column(name = "real_name_attempts", nullable = false) private int realNameAttempts;
    @Column(name = "real_name_reason", length = 255) private String realNameReason;

    @Column(name="account_birth",length=256) private String accountBirth;
    @Column(name="birth_basis",length=20) private String birthBasis;
    @Column(name="age_prompt",length=20) private String agePrompt;
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getAccountBirth() { return accountBirth; }
    public String getBirthBasis() { return birthBasis; }
    public void recordBirth(String encrypted, String basis) { accountBirth=encrypted; birthBasis=basis; }
    public String getAgePrompt() { return agePrompt; }
    public void setAgePrompt(String prompt) { agePrompt=prompt; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getPhoneHash() { return phoneHash; }
    public void setPhoneHash(String phoneHash) { this.phoneHash = phoneHash; }
    public String getPhoneMasked() { return phoneMasked; }
    public void setPhoneMasked(String phoneMasked) { this.phoneMasked = phoneMasked; }
    public String getWechatOpenid() { return wechatOpenid; }
    public void setWechatOpenid(String wechatOpenid) { this.wechatOpenid = wechatOpenid; }
    public String getWechatUnionid() { return wechatUnionid; }
    public void setWechatUnionid(String wechatUnionid) { this.wechatUnionid = wechatUnionid; }
    public String getRealNameStatus() { return realNameStatus; }
    public void setRealNameStatus(String realNameStatus) { this.realNameStatus = realNameStatus; }
    public String getRealName() { return realName; }
    public void setRealName(String realName) { this.realName = realName; }
    public String getRealNameMasked() { return realNameMasked; }
    public void setRealNameMasked(String realNameMasked) { this.realNameMasked = realNameMasked; }
    public String getIdCardNo() { return idCardNo; }
    public void setIdCardNo(String idCardNo) { this.idCardNo = idCardNo; }
    public String getIdCardMasked() { return idCardMasked; }
    public void setIdCardMasked(String idCardMasked) { this.idCardMasked = idCardMasked; }
    public String getIdCardHash() { return idCardHash; }
    public void setIdCardHash(String idCardHash) { this.idCardHash = idCardHash; }
    public LocalDateTime getRealNameVerifiedAt() { return realNameVerifiedAt; }
    public void setRealNameVerifiedAt(LocalDateTime realNameVerifiedAt) { this.realNameVerifiedAt = realNameVerifiedAt; }
    public LocalDateTime getRealNamePendingUntil() { return realNamePendingUntil; }
    public void setRealNamePendingUntil(LocalDateTime realNamePendingUntil) { this.realNamePendingUntil = realNamePendingUntil; }
    public int getRealNameAttempts() { return realNameAttempts; }
    public void setRealNameAttempts(int realNameAttempts) { this.realNameAttempts = realNameAttempts; }
    public String getRealNameReason() { return realNameReason; }
    public void setRealNameReason(String realNameReason) { this.realNameReason = realNameReason; }

    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"), inverseJoinColumns = @JoinColumn(name = "role_code"))
    private Set<Role> roles = new HashSet<>();
    protected User() { }
    public User(String id, String username, String passwordHash, String displayName) {
        this.id = id; this.username = username; this.passwordHash = passwordHash; this.displayName = displayName;
        this.createdAt = LocalDateTime.now(); this.updatedAt = this.createdAt;
    }
    public String getId() { return id; }
    public String getUsername() { return username; }
    public String getPasswordHash() { return passwordHash; }
    public boolean isPasswordSet() { return passwordSet; }
    public void setPasswordSet(boolean passwordSet) { this.passwordSet = passwordSet; }
    public String getDisplayName() { return displayName; }
    public String getStatus() { return status; }
    public String getAvatar() { return avatar; }
    public String getGender() { return gender; }
    public String getCurrentProfileId() { return currentProfileId; }
    public void setCurrentProfileId(String currentProfileId) { this.currentProfileId = currentProfileId; }
    public Set<Role> getRoles() { return roles; }
    public void addRole(Role role) { roles.add(role); }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean mustChangePassword) { this.mustChangePassword = mustChangePassword; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
}
