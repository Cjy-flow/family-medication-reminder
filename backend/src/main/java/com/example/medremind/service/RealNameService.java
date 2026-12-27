package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.AuthDtos.RealNameStatusResponse;
import com.example.medremind.dto.AuthDtos.RealNameSubmitRequest;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 实名认证业务。
 *
 * 四态流转：
 *   UNVERIFIED ──提交──▶ PENDING ──演示异步完成──▶ VERIFIED
 *        │                   │
 *        └──────提交─────────┴──▶ FAILED ──重新提交──▶ ...
 *
 * 安全约束（也是论文里可写的实现细节）：
 * - 证件号只在服务端校验，日志与响应都只出现脱敏值；
 * - 姓名、证件号加密落库，唯一性通过 HMAC 查找列保证"一人一号"；
 * - 失败次数有限制，防止把系统当成人名/证件号的枚举接口；
 * - PENDING 的自动完成只在 Mock 通道启用，真实通道应由厂商回调驱动。
 */
@Service
public class RealNameService {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UserRepository users;
    private final RealNameProvider provider;
    private final CryptoService crypto;
    private final AuditService audit;
    private final int maxAttempts;

    public RealNameService(UserRepository users, RealNameProvider provider, CryptoService crypto,
                           AuditService audit,
                           @Value("${app.realname.max-attempts:5}") int maxAttempts) {
        this.users = users;
        this.provider = provider;
        this.crypto = crypto;
        this.audit = audit;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    /** 读取时顺带推进到点的 PENDING（演示环境的"异步回调"） */
    @Transactional
    public RealNameStatusResponse status(User user) {
        refreshIfDue(user);
        return snapshot(user);
    }

    @Transactional
    public RealNameStatusResponse submit(User user, RealNameSubmitRequest req) {
        refreshIfDue(user);

        if ("VERIFIED".equals(user.getRealNameStatus())) {
            throw new BusinessException("REAL_NAME_ALREADY_VERIFIED", "该账号已完成实名认证，无需重复提交",
                HttpStatus.CONFLICT);
        }
        if ("PENDING".equals(user.getRealNameStatus())) {
            throw new BusinessException("REAL_NAME_PENDING", "实名认证审核中，请稍候", HttpStatus.CONFLICT);
        }
        if (user.getRealNameAttempts() >= maxAttempts) {
            throw new BusinessException("REAL_NAME_ATTEMPTS_EXCEEDED",
                "实名认证失败次数过多，请联系管理员处理", HttpStatus.TOO_MANY_REQUESTS);
        }

        String realName = req.realName().trim().replaceAll("\\s+", " ");
        IdCardValidator.Result idCard = IdCardValidator.validate(req.idCardNo());
        if (!idCard.valid()) {
            throw new BusinessException("INVALID_ID_CARD", idCard.reason(), HttpStatus.BAD_REQUEST);
        }
        // 开题/演示约定：未满 16 周岁不能完成实名认证
        if (idCard.age() < 16) {
            throw new BusinessException("REAL_NAME_UNDERAGE", "未满 16 周岁，暂不能完成实名认证",
                HttpStatus.BAD_REQUEST);
        }

        String idCardHash = crypto.lookupHash(idCard.normalized());
        users.findByIdCardHash(idCardHash).filter(other -> !other.getId().equals(user.getId()))
            .ifPresent(other -> {
                throw new BusinessException("ID_CARD_ALREADY_BOUND",
                    "该身份证号已被其他账号实名认证，不能重复绑定", HttpStatus.CONFLICT);
            });

        RealNameProvider.Result result = provider.verify(realName, idCard);
        int attempts = user.getRealNameAttempts() + 1;
        LocalDateTime now = LocalDateTime.now();

        switch (result.status()) {
            case PASS -> persistVerified(user, realName, idCard, idCardHash, attempts, now);
            case PENDING -> persistPending(user, realName, idCard, idCardHash, attempts, now, result);
            case FAIL -> persistFailed(user, result.reason(), attempts);
        }

        // audit_logs.result 的取值受 CHECK 约束限制（SUCCESS/DENIED/FAILED），
        // 核验的 PASS/PENDING/FAIL 细状态放在 summary 里，不能直接写进 result。
        String auditResult = result.status() == RealNameProvider.Status.FAIL ? "FAILED" : "SUCCESS";
        audit.record(user, "REAL_NAME_SUBMIT", "USER", user.getId(), auditResult,
            Map.of("status", result.status().name(), "attempts", attempts));
        return snapshot(user);
    }

    /**
     * PENDING 到点后自动转为 VERIFIED。
     *
     * 只在 Mock 通道启用：真实厂商是异步回调，若这里也自动通过，
     * 生产环境会出现"没等核验结果就自己认证成功"的严重漏洞。
     */
    private void refreshIfDue(User user) {
        if (!provider.mock() || !"PENDING".equals(user.getRealNameStatus())) return;
        LocalDateTime due = user.getRealNamePendingUntil();
        if (due == null || LocalDateTime.now().isBefore(due)) return;
        LocalDateTime now = LocalDateTime.now();
        if (users.markRealNameVerified(user.getId(), now) > 0) {
            user.setRealNameStatus("VERIFIED");
            user.setRealNameVerifiedAt(now);
            user.setRealNamePendingUntil(null);
            user.setRealNameReason(null);
        }
    }

    private void persistVerified(User user, String realName, IdCardValidator.Result idCard,
                                 String idCardHash, int attempts, LocalDateTime now) {
        String nameMasked = maskName(realName);
        String cardMasked = maskIdCard(idCard.normalized());
        users.updateRealName(user.getId(), "VERIFIED", crypto.encrypt(realName), nameMasked,
            crypto.encrypt(idCard.normalized()), cardMasked, idCardHash, now, null, attempts, null);
        user.setRealNameStatus("VERIFIED");
        user.setRealName(crypto.encrypt(realName));
        user.setRealNameMasked(nameMasked);
        user.setIdCardNo(crypto.encrypt(idCard.normalized()));
        user.setIdCardMasked(cardMasked);
        user.setIdCardHash(idCardHash);
        user.setRealNameVerifiedAt(now);
        user.setRealNamePendingUntil(null);
        user.setRealNameAttempts(attempts);
        user.setRealNameReason(null);
    }

    private void persistPending(User user, String realName, IdCardValidator.Result idCard, String idCardHash,
                                int attempts, LocalDateTime now, RealNameProvider.Result result) {
        int seconds = Math.max(1, result.pendingSeconds());
        LocalDateTime due = now.plusSeconds(seconds);
        String nameMasked = maskName(realName);
        String cardMasked = maskIdCard(idCard.normalized());
        users.updateRealName(user.getId(), "PENDING", crypto.encrypt(realName), nameMasked,
            crypto.encrypt(idCard.normalized()), cardMasked, idCardHash, null, due, attempts, null);
        user.setRealNameStatus("PENDING");
        user.setRealName(crypto.encrypt(realName));
        user.setRealNameMasked(nameMasked);
        user.setIdCardNo(crypto.encrypt(idCard.normalized()));
        user.setIdCardMasked(cardMasked);
        user.setIdCardHash(idCardHash);
        user.setRealNameVerifiedAt(null);
        user.setRealNamePendingUntil(due);
        user.setRealNameAttempts(attempts);
        user.setRealNameReason(null);
    }

    /**
     * 失败不保留姓名/证件号：失败记录没有留存价值，少存一份明文风险就少一份。
     * 只留下脱敏到无法还原的原因与次数。
     */
    private void persistFailed(User user, String reason, int attempts) {
        String safeReason = truncate(reason == null || reason.isBlank() ? "实名信息核验未通过" : reason);
        users.updateRealName(user.getId(), "FAILED", null, null, null, null, null, null, null,
            attempts, safeReason);
        user.setRealNameStatus("FAILED");
        user.setRealName(null);
        user.setRealNameMasked(null);
        user.setIdCardNo(null);
        user.setIdCardMasked(null);
        user.setIdCardHash(null);
        user.setRealNameVerifiedAt(null);
        user.setRealNamePendingUntil(null);
        user.setRealNameAttempts(attempts);
        user.setRealNameReason(safeReason);
    }

    private RealNameStatusResponse snapshot(User user) {
        String status = user.getRealNameStatus() == null ? "UNVERIFIED" : user.getRealNameStatus();
        long pendingSeconds = 0;
        if ("PENDING".equals(status) && user.getRealNamePendingUntil() != null) {
            pendingSeconds = Math.max(0, Duration.between(LocalDateTime.now(), user.getRealNamePendingUntil()).getSeconds());
        }
        String verifiedAt = user.getRealNameVerifiedAt() == null ? null
            : TIME_FORMAT.format(user.getRealNameVerifiedAt());
        int remaining = Math.max(0, maxAttempts - user.getRealNameAttempts());
        return new RealNameStatusResponse(status, user.getRealNameMasked(), user.getIdCardMasked(),
            verifiedAt, user.getRealNameReason(), remaining, pendingSeconds, provider.mock());
    }

    /* ------------------------------ 脱敏 ------------------------------ */

    /** 陈** 风格：只保留姓氏首字，长度与原名无关，避免从星号数量反推名字长度 */
    static String maskName(String name) {
        if (name == null || name.isBlank()) return null;
        return name.substring(0, 1) + "**";
    }

    /** 4****1234 风格：保留首位与末四位，中间固定四个星号 */
    static String maskIdCard(String idCard) {
        if (idCard == null || idCard.length() < 6) return "****";
        return idCard.charAt(0) + "****" + idCard.substring(idCard.length() - 4);
    }

    private static String truncate(String value) {
        return value.length() <= 255 ? value : value.substring(0, 255);
    }
}
