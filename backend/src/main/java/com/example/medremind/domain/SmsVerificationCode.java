package com.example.medremind.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 短信验证码。
 *
 * 为什么落库而不是只放 Redis：本项目的 Redis 是可选缓存（CACHE_TYPE=simple 时
 * 完全不用），登录验证码不能依赖一个可能没启动的组件。表很小，按手机号哈希
 * 建索引即可；历史行保留用于排查刷码行为，过期后不再参与校验。
 */
@Entity
@Table(name = "sms_verification_codes")
public class SmsVerificationCode {
    @Id
    @Column(columnDefinition = "char(36)")
    private String id;

    /** 手机号的 HMAC 查找列；不存明文手机号 */
    @Column(name = "phone_hash", nullable = false, length = 64)
    private String phoneHash;

    /** LOGIN / REGISTER / BIND */
    @Column(nullable = false, length = 24)
    private String scene;

    /** AES-256-GCM 密文 */
    @Column(name = "code_cipher", nullable = false)
    private String codeCipher;

    /** 可选：已登录用户绑定手机号时记录归属，便于注销时清理 */
    @Column(name = "user_id", columnDefinition = "char(36)")
    private String userId;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "consumed_at")
    private LocalDateTime consumedAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected SmsVerificationCode() { }

    public SmsVerificationCode(String id, String phoneHash, String scene, String codeCipher,
                               String userId, LocalDateTime expiresAt, LocalDateTime createdAt) {
        this.id = id;
        this.phoneHash = phoneHash;
        this.scene = scene;
        this.codeCipher = codeCipher;
        this.userId = userId;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getPhoneHash() { return phoneHash; }
    public String getScene() { return scene; }
    public String getCodeCipher() { return codeCipher; }
    public String getUserId() { return userId; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public LocalDateTime getConsumedAt() { return consumedAt; }
    public int getAttempts() { return attempts; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
