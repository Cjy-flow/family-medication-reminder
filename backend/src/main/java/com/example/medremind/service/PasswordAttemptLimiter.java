package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 密码登录失败次数限制（进程内）。
 *
 * 短信验证码有 60 秒冷却与每小时上限、实名核验有失败上限，但密码登录此前没有阻力，
 * 同一账号可以被无限次试密码。这里按"登录标识"计数（手机号哈希 / 管理员用户名，不含明文密码）：
 * - 连续输错 {@code maxAttempts} 次后锁定 {@code lockMinutes} 分钟，锁定期间即使密码正确也返回 429；
 * - 登录成功立即清零；失败记录超过 {@code failureWindowMinutes} 未再出错，也视为不再连续；
 * - 锁定到期后计数从 0 重新开始（不是再错一次就永久锁死）。
 *
 * 计数只存在当前进程内存里，多实例部署时各实例独立——与 AI 语音限流同一取舍：
 * 目的是挡住在线穷举，不承担分布式风控；重启即清空，也不把任何凭据写到磁盘。
 */
@Component
public class PasswordAttemptLimiter {
    /** 进程内 Map 的兜底清理阈值，避免被大量不同手机号/用户名撑爆内存 */
    private static final int CLEANUP_THRESHOLD = 10_000;

    private final int maxAttempts;
    private final long lockMillis;
    private final long failureWindowMillis;
    private final LongSupplier clock;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    @Autowired
    public PasswordAttemptLimiter(@Value("${app.auth.password-max-attempts:5}") int maxAttempts,
                                  @Value("${app.auth.password-lock-minutes:10}") int lockMinutes,
                                  @Value("${app.auth.password-failure-window-minutes:30}") int failureWindowMinutes) {
        this(maxAttempts, lockMinutes, failureWindowMinutes, System::currentTimeMillis);
    }

    /** 可注入时钟的构造器，供单元测试验证锁定到期与失败窗口，不依赖真实等待 */
    PasswordAttemptLimiter(int maxAttempts, int lockMinutes, int failureWindowMinutes, LongSupplier clock) {
        this.maxAttempts = Math.max(1, maxAttempts);
        this.lockMillis = Math.max(1, lockMinutes) * 60_000L;
        this.failureWindowMillis = Math.max(1, failureWindowMinutes) * 60_000L;
        this.clock = clock;
    }

    /** 当前是否处于锁定期；命中则抛出 429，提示还需等待的分钟数 */
    public void checkNotLocked(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt == null) return;
        long now = clock.getAsLong();
        synchronized (attempt) {
            if (attempt.lockedUntil > now) throw locked(attempt.lockedUntil - now);
            // 锁定已到期：计数清零，从下一次失败重新累计
            if (attempt.lockedUntil != 0) attempts.remove(key, attempt);
        }
    }

    /**
     * 记录一次密码不匹配。
     * 未到上限时正常返回（由调用方继续抛 PASSWORD_MISMATCH）；
     * 本次失败恰好达到上限或仍处于锁定期时，直接抛 LOGIN_LOCKED。
     */
    public void recordFailure(String key) {
        long now = clock.getAsLong();
        if (attempts.size() > CLEANUP_THRESHOLD) cleanup(now);
        Attempt attempt = attempts.computeIfAbsent(key, ignored -> new Attempt());
        synchronized (attempt) {
            if (attempt.lockedUntil > now) throw locked(attempt.lockedUntil - now);
            boolean stale = attempt.lockedUntil != 0
                || (attempt.lastFailureAt != 0 && now - attempt.lastFailureAt > failureWindowMillis);
            if (stale) {
                attempt.failures = 0;
                attempt.lockedUntil = 0;
            }
            attempt.failures++;
            attempt.lastFailureAt = now;
            if (attempt.failures >= maxAttempts) {
                attempt.lockedUntil = now + lockMillis;
                throw locked(lockMillis);
            }
        }
    }

    /** 登录成功：清零该标识的失败记录 */
    public void recordSuccess(String key) {
        attempts.remove(key);
    }

    private static BusinessException locked(long remainingMillis) {
        long minutes = Math.max(1, (remainingMillis + 59_999) / 60_000);
        return new BusinessException("LOGIN_LOCKED",
            "密码错误次数过多，请 " + minutes + " 分钟后再试", HttpStatus.TOO_MANY_REQUESTS);
    }

    private void cleanup(long now) {
        attempts.entrySet().removeIf(entry -> {
            Attempt attempt = entry.getValue();
            synchronized (attempt) {
                return attempt.lockedUntil <= now
                    && (attempt.lastFailureAt == 0 || now - attempt.lastFailureAt > failureWindowMillis);
            }
        });
    }

    private static final class Attempt {
        private int failures;
        private long lastFailureAt;
        private long lockedUntil;
    }
}