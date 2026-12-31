package com.example.medremind.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

/**
 * 本地 Ollama 适配器（默认选项）：数据不出本机，可离线演示。
 * 接口文档：POST /api/chat  { model, messages:[{role,content}], stream:false }
 */
public class OllamaAiProvider implements AiProvider {
    private static final Logger log = LoggerFactory.getLogger(OllamaAiProvider.class);

    private final RestClient client;
    private final AiProperties.Ollama config;

    public OllamaAiProvider(RestClient client, AiProperties.Ollama config) {
        this.client = client;
        this.config = config;
    }

    @Override public String code() { return "OLLAMA"; }

    @Override public boolean available() {
        return config.getBaseUrl() != null && !config.getBaseUrl().isBlank()
            && config.getModel() != null && !config.getModel().isBlank();
    }

    @Override public String complete(String systemPrompt, String userPrompt) {
        try {
            JsonNode response = request(systemPrompt,userPrompt,false)
                .retrieve()
                .body(JsonNode.class);
            String content = response == null ? null : response.path("message").path("content").asText(null);
            if (content == null || content.isBlank()) throw new Unavailable("Ollama 未返回内容");
            return content.trim();
        } catch (Unavailable e) {
            throw e;
        } catch (Exception e) {
            log.warn("调用本地 Ollama 失败 baseUrl={} model={} 原因={}", config.getBaseUrl(), config.getModel(), e.getClass().getSimpleName());
            throw new Unavailable("本地模型暂时不可用", e);
        }
    }

    private RestClient.RequestBodySpec request(String systemPrompt, String userPrompt, boolean streaming) {
        return client.post()
                .uri(config.getBaseUrl() + "/api/chat")
                .body(Map.of(
                    "model", config.getModel(),
                    "stream", streaming,
                    "options", Map.of("temperature", 0.2),
                    "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt))));
    }

    @Override public String stream(String systemPrompt, String userPrompt, java.util.function.Consumer<String> emit) {
        try {
            return AiStreamReader.read(request(systemPrompt,userPrompt,true),true,emit);
        } catch (org.springframework.web.client.RestClientException e) {
            throw new Unavailable("模型数据流异常");
        }
    }
}
