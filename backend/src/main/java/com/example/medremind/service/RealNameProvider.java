package com.example.medremind.service;

/**
 * 实名核验通道抽象。
 *
 * 业务层已经用自己的算法完成了格式、出生日期、校验位与年龄校验；
 * 这一层只回答"姓名与证件号是否匹配"。
 *
 * 演示环境用 MockRealNameProvider：按约定数据返回 PASS / PENDING / FAIL，
 * 不联网、不比对真实公民信息；生产环境用 GatewayRealNameProvider
 * （公安一所、运营商或云厂商的实名核验接口），业务与页面逻辑完全不变。
 */
public interface RealNameProvider {

    enum Status { PASS, PENDING, FAIL }

    /**
     * @param reason         失败原因（可直接展示给用户，不得包含完整身份证号）
     * @param pendingSeconds 仅 PENDING 有意义：预计多久后出结果
     */
    record Result(Status status, String reason, int pendingSeconds) {
        public static Result pass() { return new Result(Status.PASS, null, 0); }
        public static Result fail(String reason) { return new Result(Status.FAIL, reason, 0); }
        public static Result pending(int seconds) { return new Result(Status.PENDING, null, seconds); }
    }

    boolean mock();

    Result verify(String realName, IdCardValidator.Result idCard);
}
