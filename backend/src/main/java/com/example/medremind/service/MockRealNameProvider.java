package com.example.medremind.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 毕设演示用实名核验器：不调用任何真实核验服务。
 *
 * 约定数据（可直接写进答辩演示脚本）：
 * - 姓名含"失败"                  → 认证失败，可重新提交；
 * - 姓名含"审核"                  → 认证中，pendingSeconds 秒后自动变为已认证；
 * - 其余通过本地校验（18 位、出生日期、GB 11643 校验位、年满 16 周岁）→ 已认证。
 *
 * 身份证号末位为 X 的合法号码同样走成功路径，方便演示"校验位"这个算法点。
 * 以上规则只在 Mock 通道生效；生产环境由 DemoModeGuard 阻止启动。
 */
@Component
@ConditionalOnProperty(name = "app.realname.provider", havingValue = "mock", matchIfMissing = true)
public class MockRealNameProvider implements RealNameProvider {
    private static final Logger log = LoggerFactory.getLogger(MockRealNameProvider.class);

    private final int pendingSeconds;

    public MockRealNameProvider(@Value("${app.realname.mock-pending-seconds:3}") int pendingSeconds) {
        this.pendingSeconds = Math.max(1, pendingSeconds);
    }

    @Override public boolean mock() { return true; }

    @Override
    public Result verify(String realName, IdCardValidator.Result idCard) {
        // 只打印脱敏信息：日志里出现完整姓名+身份证号是合规事故的常见来源。
        String maskedName = realName == null || realName.isEmpty() ? "***" : realName.substring(0, 1) + "**";
        log.info("[演示实名] 姓名={} 证件尾号={} 年龄={} 未调用真实核验服务",
            maskedName, idCard.normalized().substring(14), idCard.age());

        if (realName != null && realName.contains("失败")) {
            return Result.fail("姓名与证件号不匹配（演示数据），请核对后重新提交");
        }
        if (realName != null && realName.contains("审核")) {
            return Result.pending(pendingSeconds);
        }
        return Result.pass();
    }
}
