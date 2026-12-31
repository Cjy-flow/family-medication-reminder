package com.example.medremind.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

/**
 * 外部 API 适配器（OpenAI 兼容协议，如 DeepSeek / 通义 / GLM 等）。
 * 密钥只从环境变量读取，不写进代码库、不回传前端。
 */
public class ExternalApiAiProvider implements AiProvider {
    private static final Logger log = LoggerFactory.getLogger(ExternalApiAiProvider.class);

    private final RestClient client;
    private final AiProperties.External config;

    public ExternalApiAiProvider(RestClient client, AiProperties.External config) {
        this.client = client;
        this.config = config;
    }

    @Override public String code() { return "EXTERNAL_API"; }

    @Override public boolean available() {
        return config.getBaseUrl() != null && !config.getBaseUrl().isBlank()
            && config.getApiKey() != null && !config.getApiKey().isBlank()
            && config.getModel() != null && !config.getModel().isBlank();
    }

    @Override public String complete(String systemPrompt, String userPrompt) {
        try {
            JsonNode response = request(systemPrompt,userPrompt,false)
                .retrieve()
                .body(JsonNode.class);
            String content = response == null ? null : response.path("choices").path(0).path("message").path("content").asText(null);
            if (content == null || content.isBlank()) throw new Unavailable("外部接口未返回内容");
            return content.trim();
        } catch (Unavailable e) {
            throw e;
        } catch (Exception e) {
            log.warn("调用外部问答接口失败 model={} 原因={}", config.getModel(), e.getClass().getSimpleName());
            throw new Unavailable("外部问答接口暂时不可用", e);
        }
    }

    private RestClient.RequestBodySpec request(String systemPrompt, String userPrompt, boolean streaming) {
        return client.post()
                .uri(config.getBaseUrl() + config.getPath())
                .header("Authorization", "Bearer " + config.getApiKey())
                .body(Map.of(
                    "model", config.getModel(),
                    "temperature", 0.2,
                    "stream", streaming,
                    "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt))));
    }

    @Override public String stream(String systemPrompt, String userPrompt, java.util.function.Consumer<String> emit) {
        try {
            return AiStreamReader.read(request(systemPrompt,userPrompt,true),false,emit);
        } catch (org.springframework.web.client.RestClientException e) {
            throw new Unavailable("模型数据流异常");
        }
    }
}
