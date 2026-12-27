package com.example.medremind.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 毕设演示用短信通道：不调用任何外部服务。
 *
 * 只在 app.sms.provider=mock（默认值）时装配。生产环境必须改成 gateway，
 * 且 DemoModeGuard 会在 app.env=prod 时直接拒绝启动，避免"演示后门"被带上线。
 */
@Component
@ConditionalOnProperty(name = "app.sms.provider", havingValue = "mock", matchIfMissing = true)
public class MockSmsProvider implements SmsProvider {
    private static final Logger log = LoggerFactory.getLogger(MockSmsProvider.class);

    @Override public boolean mock() { return true; }

    @Override
    public void send(String phone, String scene, String code) {
        log.info("[演示短信] 手机号={} 场景={}（未调用真实短信服务）", PhoneNumbers.mask(phone), scene);
    }
}
