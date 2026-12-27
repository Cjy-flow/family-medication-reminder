package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 微信小程序登录：code → openid。
 *
 * 真实链路：GET https://api.weixin.qq.com/sns/jscode2session
 * 需要小程序 AppID + AppSecret，免费，但 AppSecret 不能进代码库，
 * 只从环境变量 WECHAT_APP_ID / WECHAT_APP_SECRET 读取。
 *
 * 演示链路：没有配置 AppSecret 时，用客户端生成的稳定 deviceId 派生一个
 * 假 openid（mock_xxx）。这样同一个微信号在开发者工具里反复登录仍是同一个账号，
 * 不会每点一次就多出一个新用户。AppSecret 配好后自动切到真实链路，业务代码不变。
 *
 * session_key 只在本次请求内使用，不落库、不写日志。
 */
@Component
public class WeChatService {
    private static final Logger log = LoggerFactory.getLogger(WeChatService.class);
    private static final String CODE2SESSION = "https://api.weixin.qq.com/sns/jscode2session";

    private final String appId;
    private final String appSecret;
    private final boolean mockEnabled;
    private final ObjectMapper json;
    private final RestClient client;

    public WeChatService(@Value("${app.wechat.app-id:}") String appId,
                         @Value("${app.wechat.app-secret:}") String appSecret,
                         @Value("${app.wechat.mock-enabled:true}") boolean mockEnabled,
                         @Value("${app.wechat.timeout-seconds:5}") int timeoutSeconds,
                         ObjectMapper json) {
        this.appId = appId == null ? "" : appId.trim();
        this.appSecret = appSecret == null ? "" : appSecret.trim();
        this.mockEnabled = mockEnabled;
        this.json = json;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutSeconds * 1000);
        factory.setReadTimeout(timeoutSeconds * 1000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    public record Session(String openid, String unionid, boolean mock) { }

    public boolean realConfigured() { return !appId.isBlank() && !appSecret.isBlank(); }

    /**
     * @param code      wx.login 返回的一次性 code
     * @param deviceId  小程序本地稳定标识；仅在模拟链路中使用，真实链路忽略
     */
    public Session code2session(String code, String deviceId) {
        if (realConfigured()) return realSession(code);

        if (!mockEnabled) {
            throw new BusinessException("WECHAT_NOT_CONFIGURED",
                "微信登录尚未配置，请设置 WECHAT_APP_ID 与 WECHAT_APP_SECRET", HttpStatus.SERVICE_UNAVAILABLE);
        }
        String seed = deviceId == null || deviceId.isBlank() ? code : deviceId.trim();
        String openid = "mock_" + sha256Hex(seed).substring(0, 24);
        log.debug("微信登录使用模拟 openid（演示环境，未调用 code2session）");
        return new Session(openid, null, true);
    }

    private Session realSession(String code) {
        URI uri = UriComponentsBuilder.fromUriString(CODE2SESSION)
            .queryParam("appid", appId)
            .queryParam("secret", appSecret)
            .queryParam("js_code", code)
            .queryParam("grant_type", "authorization_code")
            .build().encode().toUri();
        String body;
        try {
            body = client.get().uri(uri).retrieve().body(String.class);
        } catch (Exception e) {
            log.warn("微信 code2session 调用失败：{}", e.getClass().getSimpleName());
            throw new BusinessException("WECHAT_UNAVAILABLE", "微信服务暂时不可用，请稍后重试", HttpStatus.BAD_GATEWAY);
        }
        try {
            JsonNode node = json.readTree(body == null ? "{}" : body);
            int errcode = node.path("errcode").asInt(0);
            if (errcode != 0) throw fromWeChatError(errcode);
            String openid = node.path("openid").asText("");
            if (openid.isBlank()) {
                throw new BusinessException("WECHAT_LOGIN_FAILED", "微信登录失败，请重试", HttpStatus.BAD_GATEWAY);
            }
            String unionid = node.path("unionid").asText("");
            return new Session(openid, unionid.isBlank() ? null : unionid, false);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("微信 code2session 响应解析失败：{}", e.getClass().getSimpleName());
            throw new BusinessException("WECHAT_LOGIN_FAILED", "微信登录失败，请重试", HttpStatus.BAD_GATEWAY);
        }
    }

    /** 微信错误码 -> 用户能看懂的提示；不把 errmsg 原样透出（可能含内部信息） */
    private static BusinessException fromWeChatError(int errcode) {
        return switch (errcode) {
            case 40029 -> new BusinessException("WECHAT_CODE_INVALID", "微信登录凭证无效，请重试", HttpStatus.UNAUTHORIZED);
            case 40163 -> new BusinessException("WECHAT_CODE_USED", "微信登录凭证已被使用，请重试", HttpStatus.UNAUTHORIZED);
            case 45011 -> new BusinessException("WECHAT_RATE_LIMITED", "微信登录过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS);
            case -1 -> new BusinessException("WECHAT_BUSY", "微信服务繁忙，请稍后重试", HttpStatus.BAD_GATEWAY);
            default -> new BusinessException("WECHAT_LOGIN_FAILED", "微信登录失败（错误码 " + errcode + "），请重试", HttpStatus.BAD_GATEWAY);
        };
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("无法生成模拟 openid", e);
        }
    }
}
