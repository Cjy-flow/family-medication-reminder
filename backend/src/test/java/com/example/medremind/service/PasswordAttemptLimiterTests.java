package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 密码失败限流器的纯单元测试：用可拨动的假时钟验证
 * "锁 10 分钟、到期自动解封、超窗口不连续、成功清零"这几条时间语义，
 * 不需要真的等 10 分钟，也不启动 Spring。
 */
class PasswordAttemptLimiterTests {

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final PasswordAttemptLimiter limiter = new PasswordAttemptLimiter(5, 10, 30, now::get);

    @Test
    void locksOnTheFifthFailureAndReportsRemainingMinutes() {
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("phone:abc");
            assertThatCode(() -> limiter.checkNotLocked("phone:abc")).doesNotThrowAnyException();
        }
        BusinessException locked = assertThrows(BusinessException.class, () -> limiter.recordFailure("phone:abc"));
        assertThat(locked.getCode()).isEqualTo("LOGIN_LOCKED");
        assertThat(locked.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(locked.getMessage()).contains("10 分钟");

        // 锁定期内连"查一下是否被锁"都直接拒绝，调用方不会走到密码比对
        BusinessException blocked = assertThrows(BusinessException.class, () -> limiter.checkNotLocked("phone:abc"));
        assertThat(blocked.getCode()).isEqualTo("LOGIN_LOCKED");

        // 过了 4 分钟：提示还剩约 6 分钟（向上取整）
        now.addAndGet(4 * 60_000L);
        BusinessException halfway = assertThrows(BusinessException.class, () -> limiter.checkNotLocked("phone:abc"));
        assertThat(halfway.getMessage()).contains("6 分钟");
    }

    @Test
    void unlocksAfterLockExpiresAndStartsCountingFromZero() {
        for (int i = 0; i < 4; i++) {
            assertThatCode(() -> limiter.recordFailure("phone:abc")).doesNotThrowAnyException();
        }
        assertThrows(BusinessException.class, () -> limiter.recordFailure("phone:abc"));
        now.addAndGet(10 * 60_000L + 1);
        // 到期自动解封
        assertThatCode(() -> limiter.checkNotLocked("phone:abc")).doesNotThrowAnyException();
        // 再错 1 次只是普通的第 1 次失败，不再是被锁
        assertThatCode(() -> limiter.recordFailure("phone:abc")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkNotLocked("phone:abc")).doesNotThrowAnyException();
    }

    @Test
    void failuresSpreadBeyondTheWindowDoNotAccumulate() {
        for (int i = 0; i < 4; i++) limiter.recordFailure("admin:boss");
        // 隔了 31 分钟（超过 30 分钟窗口）再错一次：不算连续，从 1 重新计
        now.addAndGet(31 * 60_000L);
        assertThatCode(() -> limiter.recordFailure("admin:boss")).doesNotThrowAnyException();
        for (int i = 0; i < 3; i++) assertThatCode(() -> limiter.recordFailure("admin:boss")).doesNotThrowAnyException();
        // 至此窗口内累计 5 次（那次超窗口的不算），第 5 次应该锁
        BusinessException locked = assertThrows(BusinessException.class, () -> limiter.recordFailure("admin:boss"));
        assertThat(locked.getCode()).isEqualTo("LOGIN_LOCKED");
    }

    @Test
    void successClearsFailuresAndKeysAreIndependent() {
        for (int i = 0; i < 4; i++) limiter.recordFailure("phone:abc");
        limiter.recordSuccess("phone:abc");
        for (int i = 0; i < 4; i++) {
            assertThatCode(() -> limiter.recordFailure("phone:abc")).doesNotThrowAnyException();
        }

        // 另一个标识（另一个手机号 / 管理员）完全不受影响
        assertThatCode(() -> limiter.checkNotLocked("phone:other")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.recordFailure("phone:other")).doesNotThrowAnyException();
    }

    @Test
    void lockExpiresEvenIfCheckHappensLongAfterwards() {
        for (int i = 0; i < 4; i++) {
            assertThatCode(() -> limiter.recordFailure("phone:abc")).doesNotThrowAnyException();
        }
        assertThrows(BusinessException.class, () -> limiter.recordFailure("phone:abc"));
        now.addAndGet(60 * 60_000L);
        assertThatCode(() -> limiter.recordFailure("phone:abc")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkNotLocked("phone:abc")).doesNotThrowAnyException();
    }
}