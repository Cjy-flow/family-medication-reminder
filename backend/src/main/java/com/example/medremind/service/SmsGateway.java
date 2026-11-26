package com.example.medremind.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.net.URI;
import java.util.Map;

/** Backend-configured adapter. The gateway must use requestId as an idempotency key. */
@Component
public class SmsGateway {
    private final String url, token;
    private final RestClient client;
    public SmsGateway(@Value("${app.reminder.sms-url:}") String url,@Value("${app.reminder.sms-token:}") String token) {
        this.url=url;this.token=token;
        var factory=new SimpleClientHttpRequestFactory();factory.setConnectTimeout(3000);factory.setReadTimeout(5000);
        client=RestClient.builder().requestFactory(factory).build();
    }
    public boolean configured() { return url!=null && !url.isBlank(); }
    public void send(String phone,String template,Map<String,String> parameters,String requestId) {
        if(!configured()) throw new IllegalStateException("SMS_NOT_CONFIGURED");
        URI uri=URI.create(url);
        if(!"https".equalsIgnoreCase(uri.getScheme()) && !("http".equalsIgnoreCase(uri.getScheme()) && java.util.Set.of("127.0.0.1","localhost").contains(uri.getHost()))) throw new IllegalStateException("SMS_REQUIRES_HTTPS");
        var request=client.post().uri(uri).header("Idempotency-Key",requestId);
        if(token!=null&&!token.isBlank()) request.header("Authorization","Bearer "+token);
        request.body(Map.of("phone",phone,"template",template,"parameters",parameters,"requestId",requestId)).retrieve().toBodilessEntity();
    }
}
