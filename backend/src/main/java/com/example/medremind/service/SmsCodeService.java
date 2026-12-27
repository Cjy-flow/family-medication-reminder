package com.example.medremind.service;

import com.example.medremind.domain.SmsVerificationCode;
import com.example.medremind.dto.AuthDtos.SmsSendResponse;
import com.example.medremind.exception.BusinessException;
import com.example.medremind.repository.SmsVerificationCodeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 短信验证码的生成、限流、校验与消费。
 *
 * 关键设计：
 * - 验证码只存密文，比对时解密后用常量时间比较，避免通过响应时间猜码；
 * - 60 秒冷却 + 每小时上限，防止单个号码被当成免费短信炮台；
 * - 重新发送会让旧码立即失效，始终只有一个有效码；
 * - 消费是原子 UPDATE，两个并发请求使用同一验证码时只有一个能成功。
 *
 * 演示环境（Mock 通道）每次生成随机六位数字验证码，并可在响应里带回 demoCode 供前端自动填入；
 * 是否回传由 app.sms.expose-demo-code 控制，生产环境另有 DemoModeGuard 兜底。
 */
@Service
public class SmsCodeService {
    static final String RESET_PASSWORD = "RESET_PASSWORD";
    static final String WECHAT_ACCOUNT_LINK = "WECHAT_ACCOUNT_LINK";
    static final String WECHAT_UNBIND = "WECHAT_UNBIND";
    private static final Set<String> SCENES = Set.of("LOGIN", "REGISTER", "BIND", "SET_PASSWORD",
        RESET_PASSWORD, WECHAT_ACCOUNT_LINK, WECHAT_UNBIND);
    private static final int MAX_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SmsVerificationCodeRepository codes;
    private final SmsProvider provider;
    private final CryptoService crypto;
    private final int ttlSeconds;
    private final int cooldownSeconds;
    private final int maxPerHour;
    private final boolean exposeDemoCode;

    public SmsCodeService(SmsVerificationCodeRepository codes, SmsProvider provider, CryptoService crypto,
                          @Value("${app.sms.code-ttl-seconds:300}") int ttlSeconds,
                          @Value("${app.sms.cooldown-seconds:60}") int cooldownSeconds,
                          @Value("${app.sms.max-per-hour:10}") int maxPerHour,
                          @Value("${app.sms.expose-demo-code:true}") boolean exposeDemoCode) {
        this.codes = codes;
        this.provider = provider;
        this.crypto = crypto;
        this.ttlSeconds = ttlSeconds;
        this.cooldownSeconds = cooldownSeconds;
        this.maxPerHour = maxPerHour;
        this.exposeDemoCode = exposeDemoCode;
    }

    /**
     * 发送验证码。
     *
     * 整个方法在一个事务里：作废旧码、写入新码、调用通道要么一起成功，
     * 要么一起回滚。否则"旧码作废了、新码没发出去"会让用户拿着刚收到的旧码也登不进。
     */
    @Transactional
    public SmsSendResponse send(String rawPhone, String scene) {
        return send(rawPhone, scene, null);
    }

    @Transactional
    public SmsSendResponse sendForPasswordReset(String phone, String userId) {
        return send(phone, RESET_PASSWORD, userId);
    }

    @Transactional
    public SmsSendResponse sendForWechatAccount(String phone, String userId) {
        return send(phone, WECHAT_ACCOUNT_LINK, userId);
    }

    /** 解绑微信的验证码：与绑定码场景隔离，绑定时收到的码不能拿去解绑 */
    @Transactional
    public SmsSendResponse sendForWechatUnbind(String phone, String userId) {
        return send(phone, WECHAT_UNBIND, userId);
    }

    private SmsSendResponse send(String rawPhone, String scene, String userId) {
        String normalizedScene = normalizeScene(scene);
        String phone = PhoneNumbers.normalize(rawPhone);
        String phoneHash = crypto.lookupHash(phone);
        LocalDateTime now = LocalDateTime.now();

        // 1. 同一号码对同一场景 60 秒内只能发一次
        Optional<SmsVerificationCode> last =
            codes.findFirstByPhoneHashAndSceneOrderByCreatedAtDesc(phoneHash, normalizedScene);
        if (last.isPresent()) {
            long elapsed = Duration.between(last.get().getCreatedAt(), now).getSeconds();
            long wait = cooldownSeconds - elapsed;
            if (wait > 0) {
                throw new BusinessException("SMS_TOO_FREQUENT",
                    "请求过于频繁，请 " + wait + " 秒后再试", HttpStatus.TOO_MANY_REQUESTS);
            }
        }

        // 2. 每小时上限：即使每次间隔够 60 秒，也不能无限发
        long sentInLastHour = codes.countByPhoneHashAndCreatedAtAfter(phoneHash, now.minusHours(1));
        if (sentInLastHour >= maxPerHour) {
            throw new BusinessException("SMS_RATE_LIMITED",
                "该手机号获取验证码次数过多，请稍后再试", HttpStatus.TOO_MANY_REQUESTS);
        }

        // 3. 让旧码全部失效，保证同时只有一个有效码
        codes.invalidateActive(phoneHash, normalizedScene, now);

        String code = randomCode();
        SmsVerificationCode row = new SmsVerificationCode(UUID.randomUUID().toString(), phoneHash,
            normalizedScene, crypto.encrypt(code), userId, now.plusSeconds(ttlSeconds), now);
        codes.save(row);

        try {
            provider.send(phone, normalizedScene, code);
        } catch (RuntimeException failure) {
            // 没发出去就不能留下一个"有效但用户永远收不到"的码
            codes.deleteById(row.getId());
            throw failure;
        }

        boolean expose = provider.mock() && exposeDemoCode;
        return new SmsSendResponse(ttlSeconds, cooldownSeconds, provider.mock(),
            expose ? code : null, PhoneNumbers.mask(phone));
    }

    /**
     * 校验并消费验证码。
     *
     * noRollbackFor 很关键：验证码错误时我们要把 attempts + 1 落库，
     * 若按默认规则回滚，错误次数永远不会增长，"错误 5 次作废"就成了摆设。
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public void verifyAndConsume(String rawPhone, String scene, String code) {
        verifyAndConsume(rawPhone, scene, code, null);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public void verifyForPasswordReset(String phone, String code, String userId) {
        verifyAndConsume(phone, RESET_PASSWORD, code, userId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
        noRollbackFor = BusinessException.class)
    public void verifyForWechatAccount(String phone, String code, String userId) {
        verifyAndConsume(phone, WECHAT_ACCOUNT_LINK, code, userId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
        noRollbackFor = BusinessException.class)
    public void verifyForWechatUnbind(String phone, String code, String userId) {
        verifyAndConsume(phone, WECHAT_UNBIND, code, userId);
    }

    private void verifyAndConsume(String rawPhone, String scene, String code, String userId) {
        String normalizedScene = normalizeScene(scene);
        String phone = PhoneNumbers.normalize(rawPhone);
        String phoneHash = crypto.lookupHash(phone);
        LocalDateTime now = LocalDateTime.now();

        SmsVerificationCode row = codes
            .findFirstByPhoneHashAndSceneAndConsumedAtIsNullOrderByCreatedAtDesc(phoneHash, normalizedScene)
            .filter(candidate -> userId == null || userId.equals(candidate.getUserId()))
            .orElseThrow(() -> new BusinessException("SMS_CODE_EXPIRED", "验证码已失效，请重新获取", HttpStatus.BAD_REQUEST));

        if (row.getExpiresAt().isBefore(now)) {
            codes.consume(row.getId(), now);
            throw new BusinessException("SMS_CODE_EXPIRED", "验证码已过期，请重新获取", HttpStatus.BAD_REQUEST);
        }
        if (row.getAttempts() >= MAX_ATTEMPTS) {
            codes.consume(row.getId(), now);
            throw new BusinessException("SMS_CODE_LOCKED", "验证码错误次数过多，请重新获取", HttpStatus.TOO_MANY_REQUESTS);
        }

        String expected = crypto.decrypt(row.getCodeCipher());
        if (!constantTimeEquals(expected, code)) {
            codes.incrementAttempts(row.getId());
            throw new BusinessException("SMS_CODE_MISMATCH", "验证码不正确，请重新输入", HttpStatus.BAD_REQUEST);
        }

        if (codes.consume(row.getId(), now) == 0) {
            throw new BusinessException("SMS_CODE_USED", "验证码已被使用，请重新获取", HttpStatus.CONFLICT);
        }
    }

    private static String normalizeScene(String scene) {
        String value = scene == null || scene.isBlank() ? "LOGIN" : scene.trim().toUpperCase();
        if (!SCENES.contains(value)) {
            throw new BusinessException("INVALID_SMS_SCENE", "验证码场景不合法", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    private static String randomCode() {
        return String.format(java.util.Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
            actual.getBytes(StandardCharsets.UTF_8));
    }
}
