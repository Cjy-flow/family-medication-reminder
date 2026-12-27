package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.AuthDtos.PasswordResetCompleteRequest;
import com.example.medremind.dto.AuthDtos.PasswordResetTicket;
import com.example.medremind.dto.AuthDtos.SmsSendResponse;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;

@Service
public class PhonePasswordResetService {
    private static final int TICKET_SECONDS = 300;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final UserRepository users;
    private final CryptoService crypto;
    private final SmsCodeService sms;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;

    public PhonePasswordResetService(UserRepository users, CryptoService crypto, SmsCodeService sms,
                                     JdbcTemplate jdbc, PasswordEncoder encoder) {
        this.users = users;
        this.crypto = crypto;
        this.sms = sms;
        this.jdbc = jdbc;
        this.encoder = encoder;
    }

    public SmsSendResponse sendCode(String rawPhone) {
        String phone = PhoneNumbers.normalize(rawPhone);
        User user = findMember(phone);
        return sms.sendForPasswordReset(phone, user.getId());
    }

    public PasswordResetTicket verify(String rawPhone, String code) {
        String phone = PhoneNumbers.normalize(rawPhone);
        User user = findMember(phone);
        // 让短信服务单独提交消费结果和错误次数。
        sms.verifyForPasswordReset(phone, code, user.getId());
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM password_reset_grants WHERE expires_at <= ?", now);
        jdbc.update("""
            INSERT INTO password_reset_grants (token_hash, user_id, phone_hash, session_version, expires_at)
            VALUES (?, ?, ?, ?, ?)
            """, ticketHash(ticket), user.getId(), user.getPhoneHash(), user.getSessionVersion(), now.plusSeconds(TICKET_SECONDS));
        return new PasswordResetTicket(ticket, TICKET_SECONDS);
    }

    @Transactional
    public void complete(PasswordResetCompleteRequest req) {
        if (!req.newPassword().equals(req.confirmPassword())) {
            throw new BusinessException("PASSWORD_CONFIRM_MISMATCH", "两次输入的密码不一致", HttpStatus.BAD_REQUEST);
        }
        if (req.newPassword().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException("PASSWORD_TOO_LONG", "新密码不能超过 72 字节", HttpStatus.BAD_REQUEST);
        }
        String hash = ticketHash(req.ticket());
        LocalDateTime now = LocalDateTime.now();
        Grant grant = jdbc.query("""
            SELECT user_id, phone_hash, session_version FROM password_reset_grants
            WHERE token_hash = ? AND expires_at > ?
            """, (rs, row) -> new Grant(rs.getString(1), rs.getString(2), rs.getLong(3)), hash, now)
            .stream().findFirst().orElseThrow(PhonePasswordResetService::invalidTicket);

        // 同一凭证只能删除一次。改密失败时事务会将删除一起回滚。
        if (jdbc.update("DELETE FROM password_reset_grants WHERE token_hash = ? AND expires_at > ?",
            hash, LocalDateTime.now()) != 1) {
            throw invalidTicket();
        }
        if (users.updatePasswordFromReset(grant.userId(), grant.phoneHash(), grant.sessionVersion(),
            encoder.encode(req.newPassword())) != 1) {
            throw invalidTicket();
        }
    }

    private User findMember(String phone) {
        return users.findByPhoneHash(crypto.lookupHash(phone))
            .filter(user -> user.getPhone() != null && !user.getPhone().isBlank())
            .filter(user -> user.getClosedAt() == null && "ACTIVE".equals(user.getStatus()))
            .filter(user -> user.getRoles().stream().anyMatch(role -> "USER".equals(role.getCode())))
            .filter(user -> user.getRoles().stream().noneMatch(role -> "ADMIN".equals(role.getCode())))
            .orElseThrow(() -> new BusinessException("PASSWORD_RESET_ACCOUNT_UNAVAILABLE",
                "无法重设密码，请确认这是原账号绑定的手机号", HttpStatus.BAD_REQUEST));
    }

    private String ticketHash(String ticket) {
        return crypto.lookupHash("phone-password-reset:" + ticket);
    }

    private static BusinessException invalidTicket() {
        return new BusinessException("PASSWORD_RESET_TICKET_INVALID", "重设凭证已失效，请重新验证手机号",
            HttpStatus.BAD_REQUEST);
    }

    private record Grant(String userId, String phoneHash, long sessionVersion) { }
}
