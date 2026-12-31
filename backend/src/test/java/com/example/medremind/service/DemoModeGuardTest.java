package com.example.medremind.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 演示后门的环境门禁。
 *
 * 这几条断言的价值在于：它们保护的不是"功能"，而是"功能不会被误带上线"。
 * 如果哪天有人把 app.env=prod 配好、却忘了换 SMS_PROVIDER，启动必须失败。
 */
class DemoModeGuardTest {

    @Test
    void prodRejectsMockSmsChannel() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(new MockEnvironment(), "prod", "mock", "gateway", "wx-app", "wx-secret"));

        assertTrue(error.getMessage().contains("mock 短信"));
    }

    @Test
    void prodRejectsMockRealNameProvider() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(new MockEnvironment(), "prod", "gateway", "mock", "wx-app", "wx-secret"));

        assertTrue(error.getMessage().contains("mock 实名"));
    }

    @Test
    void prodRequiresWechatCredentials() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(new MockEnvironment(), "prod", "gateway", "gateway", "", ""));

        assertTrue(error.getMessage().contains("WECHAT_APP_ID"));
    }

    @Test
    void prodRejectsMissingOrSharedKeys() {
        MockEnvironment env = new MockEnvironment();
        assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(env, "prod", "gateway", "gateway", "wx-app", "wx-secret"));
        env.withProperty("app.crypto.key", "a".repeat(32)).withProperty("JWT_SECRET", "a".repeat(32));
        assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(env, "prod", "gateway", "gateway", "wx-app", "wx-secret"));
    }

    @Test
    void prodAcceptsFullyConfiguredRealProviders() {
        DemoModeGuard guard = assertDoesNotThrow(
            () -> new DemoModeGuard(new MockEnvironment().withProperty("app.crypto.key", "a".repeat(32))
                .withProperty("JWT_SECRET", "b".repeat(32)), "prod", "gateway", "gateway", "wx-app", "wx-secret"));

        assertTrue(guard.isProduction());
    }

    @Test
    void productionProfileRejectsMockAndDefaultDemoDatabase() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("production");
        assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(env, "dev", "mock", "gateway", "wx-app", "wx-secret"));
        env.setProperty("spring.datasource.url", "jdbc:mysql://localhost:3306/medremind?useUnicode=true");
        assertThrows(IllegalStateException.class,
            () -> new DemoModeGuard(env, "prod", "gateway", "gateway", "wx-app", "wx-secret"));
    }

    @Test
    void devAllowsMockForDemo() {
        DemoModeGuard guard = assertDoesNotThrow(
            () -> new DemoModeGuard(new MockEnvironment(), "dev", "mock", "mock", "", ""));

        assertTrue(!guard.isProduction());
    }
}
