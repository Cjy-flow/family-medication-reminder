package com.example.medremind.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 按 app.ai.provider 装配模型适配器。业务代码只注入 AiProvider，不感知具体实现。 */
@Configuration
@EnableConfigurationProperties(AiProperties.class)
public class AiProviderConfiguration {
    private static final Logger log = LoggerFactory.getLogger(AiProviderConfiguration.class);

    @Bean
    AiProvider aiProvider(AiProperties properties) {
        AiProperties.Ollama ollama = properties.getOllama();
        log.info("受控问答 provider={}（ollama model={} / external model={}）",
            properties.getProvider(), ollama.getModel(), properties.getExternal().getModel());

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(properties.getTimeoutSeconds() * 1000);
        RestClient client = RestClient.builder().requestFactory(factory).build();

        return switch (properties.getProvider() == null ? "none" : properties.getProvider().toLowerCase()) {
            case "ollama" -> new OllamaAiProvider(client, ollama);
            case "external" -> new ExternalApiAiProvider(client, properties.getExternal());
            default -> new UnconfiguredProvider();
        };
    }

    /** 未配置模型：available() 返回 false，业务层不会调用它，直接返回固定拒答文本。 */
    static final class UnconfiguredProvider implements AiProvider {
        @Override public String code() { return "OLLAMA"; }
        @Override public boolean available() { return false; }
        @Override public String complete(String systemPrompt, String userPrompt) {
            throw new Unavailable("未配置问答模型：请设置 AI_PROVIDER=ollama|external");
        }
    }
}
