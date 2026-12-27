package com.example.medremind.ai;

/**
 * 模型适配器。业务层只依赖这个接口，本地模型与外部 API 可以按配置切换。
 * 设计约束：适配器只负责"把提示词变成文本"，不接触数据库，也不能写业务数据。
 */
public interface AiProvider {

    /** 落库到 ai_conversations.provider 的值，必须落在数据库 CHECK 约束允许的范围内。 */
    String code();

    /** 是否已正确配置可用（未配置时业务层不会调用模型，而是返回固定拒答文本）。 */
    boolean available();

    /** 依据提示词生成回答文本。失败时抛出 {@link Unavailable}。 */
    String complete(String systemPrompt, String userPrompt);

    default String stream(String systemPrompt, String userPrompt, java.util.function.Consumer<String> emit) {
        throw new Unavailable("当前模型未接入流式回答");
    }

    /** 模型不可用/调用失败。业务层捕获后统一返回"暂时无法回答"，不使用模型常识兜底。 */
    class Unavailable extends RuntimeException {
        public Unavailable(String message) { super(message); }
        public Unavailable(String message, Throwable cause) { super(message, cause); }
    }
}
