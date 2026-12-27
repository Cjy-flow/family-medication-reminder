package com.example.medremind.service;

/**
 * 短信发送通道抽象。
 *
 * 业务层（SmsCodeService）只负责生成/校验/限流验证码，不关心"怎么发出去"。
 * 演示环境注入 MockSmsProvider（只在服务端日志打印），
 * 生产环境注入 GatewaySmsProvider（转发给真实短信网关），业务代码不变。
 * 这就是答辩时可以说明的 Provider 模式：替换实现不改调用方。
 */
public interface SmsProvider {
    /** 是否为演示用 Mock 实现；决定是否允许把验证码回传前端 */
    boolean mock();

    /**
     * 发送验证码。
     *
     * @param phone 规范化后的 11 位手机号
     * @param scene LOGIN / REGISTER / BIND / SET_PASSWORD
     * @param code  6 位验证码
     */
    void send(String phone, String scene, String code);
}
