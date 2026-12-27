package com.example.medremind.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** 仅使用配置的一次性通知模板。请求不包含档案、姓名、药名或剂量。 */
@Component
public class WeChatReminderClient {
    private final String appId, secret, template, titleKey, timeKey;
    private final RestClient http;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();

    // 微信可能返回 text/plain，按原始字节解析，错误中不携带凭证或响应正文。
    private JsonNode response(RestClient.RequestHeadersSpec<?> request) {
        byte[] body=request.retrieve().body(byte[].class);
        if (body==null) return null;
        try { return json.readTree(body); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("微信响应格式异常"); }
    }
    private String token;
    private Instant refreshAt = Instant.EPOCH;

    public WeChatReminderClient(@Value("${app.wechat.app-id:}") String appId,
                                @Value("${app.wechat.app-secret:}") String secret,
                                @Value("${app.reminder.wechat-template:}") String template,
                                @Value("${app.reminder.wechat-title-field:thing1}") String titleKey,
                                @Value("${app.reminder.wechat-time-field:time2}") String timeKey) {
        this.appId=appId.trim();
        this.secret=secret.trim();
        this.template=template.trim();
        this.titleKey=titleKey.trim();
        this.timeKey=timeKey.trim();
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(5000);
        http=RestClient.builder().baseUrl("https://api.weixin.qq.com").requestFactory(factory).build();
    }

    public String templateId() {
        return !appId.isBlank() && !secret.isBlank() && !template.isBlank()
            && titleKey.matches("thing[0-9]+") && timeKey.matches("time[0-9]+") ? template : "";
    }

    private synchronized String accessToken() {
        if (Instant.now().isBefore(refreshAt)) return token;
        var response=response(http.post().uri("/cgi-bin/stable_token")
            .body(Map.of("grant_type","client_credential","appid",appId,"secret",secret,"force_refresh",false)));
        if (response==null || response.path("access_token").asText("").isBlank())
            throw new IllegalStateException("微信凭证暂不可用");
        token=response.get("access_token").asText();
        refreshAt=Instant.now().plusSeconds(Math.max(0,response.path("expires_in").asInt()-120));
        return token;
    }

    public int send(String openid,String title,LocalDateTime time) {
        var fields=Map.of(titleKey,Map.of("value",title),
            timeKey,Map.of("value",time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))));
        var result=response(http.post().uri("/cgi-bin/message/subscribe/send?access_token={token}",accessToken())
            .body(Map.of("touser",openid,"template_id",template,"page","pages/notifications/notifications","data",fields)));
        int code=result==null ? -1 : result.path("errcode").asInt(-1);
        if (code==40001 || code==42001) synchronized(this) { refreshAt=Instant.EPOCH; }
        return code;
    }
}
