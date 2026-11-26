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
