package com.example.medremind.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * 演示后门的环境门禁。
 *
 * 毕设演示允许"演示验证码回传 + 本地实名判定"，但这些能力一旦被带上生产环境
 * 就是严重漏洞：任何人都可能通过接口获取他人手机号的验证码。因此这里做两件事：
 *
 * 1. 启动即校验：app.env=prod（或 spring.profiles.active 含 prod）时，
 *    只要短信/实名仍是 mock，或微信没配 AppID/AppSecret，直接让应用启动失败；
 * 2. 代码路径上不提供"生产环境临时打开 mock"的开关——想上线只有换成真实实现。
 *
 * 失败要发生在启动阶段而不是第一次登录时：演示配置被误带到线上的窗口
 * 通常正是"刚部署完、还没人发现"的那几分钟，启动失败是唯一能挡住它的时机。
 */
@Component
public class DemoModeGuard {
    private static final Logger log = LoggerFactory.getLogger(DemoModeGuard.class);

    private final boolean production;

    public DemoModeGuard(Environment environment,
                         @Value("${app.env:dev}") String appEnv,
                         @Value("${app.sms.provider:mock}") String smsProvider,
                         @Value("${app.realname.provider:mock}") String realNameProvider,
                         @Value("${app.wechat.app-id:}") String wechatAppId,
                         @Value("${app.wechat.app-secret:}") String wechatAppSecret) {
        this.production = "prod".equalsIgnoreCase(appEnv)
            || "production".equalsIgnoreCase(appEnv)
            || environment.acceptsProfiles(Profiles.of("prod", "production"));

        if (production) {
            if ("mock".equalsIgnoreCase(smsProvider)) {
                throw new IllegalStateException(
                    "生产环境禁止使用 mock 短信通道（app.sms.provider=mock）：演示验证码回传会让任意手机号可登录。"
                        + "请设置 SMS_PROVIDER=gateway 并配置 SMS_GATEWAY_URL/SMS_GATEWAY_TOKEN。");
            }
            if ("mock".equalsIgnoreCase(realNameProvider)) {
                throw new IllegalStateException(
                    "生产环境禁止使用 mock 实名核验（app.realname.provider=mock）。"
                        + "请设置 REALNAME_PROVIDER=gateway 并配置 REALNAME_GATEWAY_URL/REALNAME_GATEWAY_TOKEN。");
            }
            if (blank(wechatAppId) || blank(wechatAppSecret)) {
                throw new IllegalStateException(
                    "生产环境必须配置 WECHAT_APP_ID / WECHAT_APP_SECRET，禁止使用模拟 openid。");
            }
            // 防止生产部署漏配数据源时复用本机演示库。
            String url = environment.getProperty("spring.datasource.url", "");
            if (url.matches("(?i)jdbc:mysql://(localhost|127[.]0[.]0[.]1)(:3306)?/medremind([?].*)?")) {
                throw new IllegalStateException("生产环境必须配置独立的 DB_URL，禁止使用默认演示数据库");
            }
            String crypto = environment.getProperty("app.crypto.key", "").trim();
            String jwt = environment.getProperty("JWT_SECRET", "").trim();
            if (crypto.length() < 32 || jwt.length() < 32 || crypto.equals(jwt)
                || !jwt.equals(environment.getProperty("app.jwt.secret", jwt))) {
                throw new IllegalStateException("生产环境必须独立配置 APP_CRYPTO_KEY 与 JWT_SECRET，各至少 32 字符");
            }
            log.info("生产环境配置检查通过：短信与实名均使用真实通道，微信 code2session 已配置");
        } else {
            if ("mock".equalsIgnoreCase(smsProvider) || "mock".equalsIgnoreCase(realNameProvider)) {
                log.warn("当前为演示环境（app.env={}）：短信发送为本地模拟、实名核验为本地模拟，严禁用于生产", appEnv);
            }
        }
    }

    public boolean isProduction() { return production; }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
