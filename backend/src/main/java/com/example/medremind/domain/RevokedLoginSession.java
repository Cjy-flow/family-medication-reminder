package com.example.medremind.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "revoked_login_sessions")
public class RevokedLoginSession {
    @Id @Column(name="token_digest",length=64)
    private String digest;
    @Column(name="expires_at",nullable=false)
    private LocalDateTime expiresAt;
    protected RevokedLoginSession() {}
    public RevokedLoginSession(String digest, LocalDateTime expiresAt) {
        this.digest = digest;
        this.expiresAt = expiresAt;
    }
}
