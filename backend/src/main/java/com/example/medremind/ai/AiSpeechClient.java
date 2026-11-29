package com.example.medremind.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 语音转写调用：把一段录音交给配置的 ASR 接口，返回文字。
 *
 * 与问答/视觉不同，语音不是"对话模型的一种输入"，而是独立接口：
 * DeepSeek 的 ASR 是 {@code POST /v1/tools/asr}，multipart 的 {@code file} 字段，
 * 只接受 16 位 PCM WAV 或 Ogg Opus，单文件 ≤ 8 MiB、时长 ≤ 120 秒。
 * 因此小程序端必须录成 WAV/16k/单声道，不能直接丢 mp3 过来。
 *
 * 这里只负责传输，不做业务校验（大小、文件头、限流在 AiSpeechService）；
 * 音频内容与识别文本都不写日志，与图片问答的隐私口径保持一致。
 */
@Component
public class AiSpeechClient {

    private final AiProperties properties;
    private final String speechPath;
    private final RestClient client;

    public AiSpeechClient(AiProperties properties,
                          @Value("${app.ai.speech-path:/v1/tools/asr}") String speechPath) {
        this.properties = properties;
        this.speechPath = speechPath;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        // 60 秒录音的转写通常几秒内完成；给足余量但不无限等待
        factory.setReadTimeout(60000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    /**
     * 是否具备调用条件。
     *
     * 不单独要求"语音模型"配置：ASR 是独立接口，只要 provider=external 且密钥存在即可。
     * 若服务商的 Key 没有开通语音能力，接口会返回 4xx，由业务层转成可读提示。
     */
    public boolean available() {
        var config = properties.getExternal();
        return "external".equals(properties.getProvider())
            && config.getApiKey() != null && !config.getApiKey().isBlank();
    }

    /**
     * 转写一段音频。失败抛 {@link AiProvider.Unavailable}，由业务层统一转成提示。
     *
     * @param audio    完整音频字节
     * @param filename 仅用于 multipart 的文件名，服务端按内容判断格式
     * @param mime     audio/wav 或 audio/ogg
     */
    public Result transcribe(byte[] audio, String filename, String mime) {
        if (!available()) throw new AiProvider.Unavailable("语音识别未配置");
        var config = properties.getExternal();

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return filename;
            }
        });

        try {
            JsonNode response = client.post()
                .uri(config.getBaseUrl() + speechPath)
                .header("Authorization", "Bearer " + config.getApiKey())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .retrieve()
                .body(JsonNode.class);

            String text = response == null ? null : response.path("text").asText(null);
            long durationMs = response.path("duration_ms").asLong(0L);
            /*
             * 空文本不是故障：安静环境、纯噪音或没说话都会得到 ""。
             * 这时返回 200 + 空串，让客户端提示"没有听清，请再说一次"，
             * 而不是把一次正常请求记成 503。
             */
            return new Result(text == null ? "" : text.trim(), durationMs);
        } catch (AiProvider.Unavailable e) {
            throw e;
        } catch (RestClientResponseException e) {
            throw new AiProvider.Unavailable(messageFor(e.getStatusCode().value()), e);
        } catch (Exception e) {
            throw new AiProvider.Unavailable("语音识别服务暂时不可用", e);
        }
    }

    /** 把上游状态码翻译成用户能理解的一句话；不暴露上游响应体（可能含请求细节） */
    private static String messageFor(int status) {
        return switch (status) {
            case 400 -> "这段录音的格式无法识别，请重新录制";
            case 408 -> "上传超时，请检查网络后重试";
            case 413 -> "录音太大，请缩短到 60 秒以内";
            case 429 -> "语音识别请求过多，请稍后再试";
            case 503, 504 -> "语音识别服务繁忙，请稍后再试";
            default -> "语音识别失败，请稍后再试";
        };
    }

    /** 转写结果：text 为正文，durationMs 用于审计与计费核对 */
    public record Result(String text, long durationMs) { }
}
