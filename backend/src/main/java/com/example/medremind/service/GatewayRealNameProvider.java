package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Map;

/**
 * 真实实名核验网关适配器。
 *
 * 约定上游接口：POST {url}，JSON {name, idCardNo}，可选 Bearer Token；
 * 返回 {"status":"PASS|PENDING|FAIL","reason":"...","pendingSeconds":3}。
 * 不同厂商字段不同时，只需要改这个适配器，RealNameService 与前端不变。
 *
 * 与 SmsGateway 相同的安全约束：只允许 HTTPS（本机回环地址可用 HTTP），
 * 防止姓名与身份证号以明文走公网。
 */
@Component
@ConditionalOnProperty(name = "app.realname.provider", havingValue = "gateway")
public class GatewayRealNameProvider implements RealNameProvider {

    private final String url;
    private final String token;
    private final ObjectMapper json;
    private final RestClient client;

    public GatewayRealNameProvider(@Value("${app.realname.url:}") String url,
                                   @Value("${app.realname.token:}") String token,
                                   @Value("${app.realname.timeout-seconds:8}") int timeoutSeconds,
                                   ObjectMapper json) {
        this.url = url == null ? "" : url.trim();
        this.token = token == null ? "" : token.trim();
        this.json = json;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutSeconds * 1000);
        factory.setReadTimeout(timeoutSeconds * 1000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override public boolean mock() { return false; }

    @Override
    public Result verify(String realName, IdCardValidator.Result idCard) {
        if (url.isBlank()) {
            throw new BusinessException("REALNAME_NOT_CONFIGURED", "实名核验服务尚未配置，请联系管理员",
                HttpStatus.SERVICE_UNAVAILABLE);
        }
        URI uri = URI.create(url);
        boolean local = "http".equalsIgnoreCase(uri.getScheme())
            && java.util.Set.of("127.0.0.1", "localhost").contains(uri.getHost());
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !local) {
            throw new BusinessException("REALNAME_REQUIRES_HTTPS", "实名核验地址必须使用 HTTPS",
                HttpStatus.INTERNAL_SERVER_ERROR);
        }

        try {
            RestClient.RequestBodySpec request = client.post().uri(uri);
            if (!token.isBlank()) request.header("Authorization", "Bearer " + token);
            String body = request.body(Map.of("name", realName, "idCardNo", idCard.normalized()))
                .retrieve().body(String.class);
            JsonNode node = json.readTree(body == null ? "{}" : body);
            String status = node.path("status").asText("").toUpperCase();
            String reason = node.path("reason").asText("");
            int pendingSeconds = node.path("pendingSeconds").asInt(3);
            return switch (status) {
                case "PASS" -> Result.pass();
                case "FAIL" -> Result.fail(reason.isBlank() ? "实名信息核验未通过" : reason);
                case "PENDING" -> Result.pending(Math.max(1, pendingSeconds));
                default -> throw new BusinessException("REALNAME_BAD_RESPONSE",
                    "实名核验服务返回异常，请稍后重试", HttpStatus.BAD_GATEWAY);
            };
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("REALNAME_UNAVAILABLE", "实名核验服务暂时不可用，请稍后重试",
                HttpStatus.BAD_GATEWAY);
        }
    }
}
