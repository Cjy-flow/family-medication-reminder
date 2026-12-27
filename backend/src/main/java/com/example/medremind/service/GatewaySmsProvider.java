package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * 真实短信网关适配器：把验证码交给已经配置好的 SmsGateway。
 *
 * 模板名按场景区分，真实通道需要在厂商后台预先报备对应模板。
 * 网关异常统一转成 502，不把底层异常文本（可能含 URL/Token）透给客户端。
 */
@Component
@ConditionalOnProperty(name = "app.sms.provider", havingValue = "gateway")
public class GatewaySmsProvider implements SmsProvider {

    private final SmsGateway gateway;

    public GatewaySmsProvider(SmsGateway gateway) {
        this.gateway = gateway;
    }

    @Override public boolean mock() { return false; }

    @Override
    public void send(String phone, String scene, String code) {
        if (!gateway.configured()) {
            throw new BusinessException("SMS_NOT_CONFIGURED", "短信服务尚未配置，请联系管理员", HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            gateway.send(phone, template(scene), Map.of("code", code), UUID.randomUUID().toString());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("SMS_SEND_FAILED", "验证码发送失败，请稍后重试", HttpStatus.BAD_GATEWAY);
        }
    }

    private static String template(String scene) {
        return switch (scene == null ? "" : scene) {
            case "BIND" -> "BIND_PHONE";
            case "REGISTER" -> "REGISTER_CODE";
            case SmsCodeService.RESET_PASSWORD -> "RESET_PASSWORD_CODE";
            case SmsCodeService.WECHAT_ACCOUNT_LINK -> "WECHAT_ACCOUNT_LINK_CODE";
            default -> "LOGIN_CODE";
        };
    }
}
