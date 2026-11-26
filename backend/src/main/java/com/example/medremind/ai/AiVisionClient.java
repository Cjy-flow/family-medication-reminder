package com.example.medremind.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * 视觉问答调用：把「授权资料 + 用户问题 + 一张图片」交给配置的多模态模型，返回回答文本。
 *
 * 与 {@link PlanExtractionClient} 用同一套外部接口配置（OpenAI 兼容协议），
 * 区别在于这里不解析 JSON——问答的输出就是给用户看的回答文本。
 * 只在 provider=external 且配置了 AI_VISION_MODEL 时可用；
 * 未配置时业务层在发起请求前就返回固定拒答，不会拿文本模型硬答图片。
 * 密钥、图片内容与模型原文都不写日志（与计划识别的约定一致）。
 */
@Component
public class AiVisionClient {

    private final AiProperties properties;
    private final String visionModel;
    private final RestClient client;

    public AiVisionClient(AiProperties properties,
                          @Value("${app.ai.vision-model:}") String visionModel) {
        this.properties = properties;
        this.visionModel = visionModel;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(90000);
        client = RestClient.builder().requestFactory(factory).build();
    }

    /** 视觉问答是否已配置；未配置时调用方直接拒答，不发起网络请求 */
    public boolean available() {
        var config = properties.getExternal();
        return "external".equals(properties.getProvider())
            && config.getApiKey() != null && !config.getApiKey().isBlank()
            && visionModel != null && !visionModel.isBlank();
    }

    /**
     * 带图问答。失败抛 {@link AiProvider.Unavailable}，由业务层统一转为拒答回复。
     */
    public String complete(String systemPrompt, String userPrompt, byte[] image, String mime) {
        if (!available()) throw new AiProvider.Unavailable("视觉模型未配置");
        var config = properties.getExternal();
        Object content = List.of(
            Map.of("type", "text", "text", userPrompt),
            Map.of("type", "image_url", "image_url", Map.of("url",
                "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(image))));
        try {
            JsonNode response = client.post()
                .uri(config.getBaseUrl() + config.getPath())
                .header("Authorization", "Bearer " + config.getApiKey())
                .body(Map.of(
                    "model", visionModel,
                    "temperature", 0.2,
                    "stream", false,
                    "max_tokens", 1500,
                    "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", content))))
                .retrieve()
                .body(JsonNode.class);
            String answer = response == null ? null
                : response.path("choices").path(0).path("message").path("content").asText(null);
            if (answer == null || answer.isBlank()) throw new AiProvider.Unavailable("视觉接口未返回内容");
            return answer.trim();
        } catch (AiProvider.Unavailable e) {
            throw e;
        } catch (Exception e) {
            throw new AiProvider.Unavailable("视觉问答接口暂时不可用", e);
        }
    }
}
