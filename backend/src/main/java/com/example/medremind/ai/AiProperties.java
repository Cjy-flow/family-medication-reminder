package com.example.medremind.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 受控问答的模型配置。
 *
 * provider：
 * - none     未配置模型。此时不做任何模型调用，直接返回"暂时无法回答"（禁止用模型常识兜底）
 * - ollama   本地 Ollama，数据不出本机
 * - external 外部 API（OpenAI 兼容协议），密钥只从环境变量读取
 */
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {
    private String provider = "none";
    private int timeoutSeconds = 30;
    /** 进入提示词的授权资料上限，避免把过多数据发给模型 */
    private int maxContextChars = 4000;
    private final Ollama ollama = new Ollama();
    private final External external = new External();

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    public int getMaxContextChars() { return maxContextChars; }
    public void setMaxContextChars(int maxContextChars) { this.maxContextChars = maxContextChars; }
    public Ollama getOllama() { return ollama; }
    public External getExternal() { return external; }

    public static class Ollama {
        private String baseUrl = "http://localhost:11434";
        private String model = "qwen2.5:3b";

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
    }

    public static class External {
        private String baseUrl = "";
        private String path = "/v1/chat/completions";
        private String apiKey = "";
        private String model = "";

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
    }
}
