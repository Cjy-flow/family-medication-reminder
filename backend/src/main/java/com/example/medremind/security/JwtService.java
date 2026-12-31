package com.example.medremind.security;

import com.example.medremind.domain.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

@Service
public class JwtService {
    /** 微信登录后绑定手机号的一次性凭证有效期：10 分钟 */
    private static final long BIND_TICKET_SECONDS = 600;
    private static final long RECENT_PHONE_VERIFICATION_SECONDS = 300;

    private final SecretKey key; private final long expirationSeconds;
    public JwtService(@Value("${app.jwt.secret}") String secret, @Value("${app.jwt.expiration-seconds}") long expirationSeconds) {
        if (secret.length() < 32) throw new IllegalStateException("JWT 密钥至少需要32个字符");
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)); this.expirationSeconds = expirationSeconds;
    }
    public String create(User user) {
        return create(user, false);
    }

    public String createAfterPhoneVerification(User user) {
        return create(user, true);
    }

    private String create(User user, boolean phoneVerified) {
        Instant now = Instant.now();
        List<String> roles = user.getRoles().stream().map(role -> role.getCode()).sorted().toList();
        var builder = Jwts.builder().id(java.util.UUID.randomUUID().toString()).subject(user.getId()).claim("username", user.getUsername())
            .claim("roles", roles).claim("sessionVersion", user.getSessionVersion())
            .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(expirationSeconds)));
        if (phoneVerified) builder.claim("phoneVerified", true);
        return builder.signWith(key).compact();
    }

    public static boolean hasRecentPhoneVerification(Claims claims) {
        if (!Boolean.TRUE.equals(claims.get("phoneVerified")) || claims.getIssuedAt() == null) return false;
        Instant issued = claims.getIssuedAt().toInstant();
        Instant now = Instant.now();
        return !issued.isAfter(now) && issued.plusSeconds(RECENT_PHONE_VERIFICATION_SECONDS).isAfter(now);
    }

    /**
     * 微信绑定凭证。
     *
     * 它和正式的 access token 用同一把密钥签名，但 purpose 不同、subject 也不是用户 id，
     * JwtAuthenticationFilter 拿它去查用户会查不到，因此不可能被当成登录令牌使用。
     * openid 放在 claim 里而不是回传前端，客户端只拿到一张"能证明刚刚微信登录过"的票。
     */
    public String createWechatBindTicket(String openid, String unionid) {
        Instant now = Instant.now();
        var builder = Jwts.builder().subject("wechat-bind").claim("purpose", "wechat-bind")
            .claim("openid", openid).issuedAt(Date.from(now))
            .expiration(Date.from(now.plusSeconds(BIND_TICKET_SECONDS))).signWith(key);
        if (unionid != null && !unionid.isBlank()) builder.claim("unionid", unionid);
        return builder.compact();
    }

    public record BindTicket(String openid, String unionid) { }

    public BindTicket parseWechatBindTicket(String token) {
        Claims claims = parse(token);
        if (!"wechat-bind".equals(claims.get("purpose", String.class))) {
            throw new IllegalArgumentException("not a wechat bind ticket");
        }
        String openid = claims.get("openid", String.class);
        if (openid == null || openid.isBlank()) throw new IllegalArgumentException("openid missing");
        return new BindTicket(openid, claims.get("unionid", String.class));
    }

    public long getBindTicketSeconds() { return BIND_TICKET_SECONDS; }

    public Claims parse(String token) { return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload(); }
    public long getExpirationSeconds() { return expirationSeconds; }
}
