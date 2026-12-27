package com.example.medremind.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.client.RestClient;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** 两种已配置模型的真实流式协议。只有读到明确终止信号，服务层才能落库并结束回复。 */
final class AiStreamReader {
    private static final ObjectMapper JSON = new ObjectMapper();

    static String read(RestClient.RequestBodySpec request, boolean ollama, Consumer<String> emit) {
        return request.exchange((req, response) -> {
            if (!response.getStatusCode().is2xxSuccessful()) throw new AiProvider.Unavailable("模型未能响应");
            try (var reader = new BufferedReader(new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
                return decode(reader, ollama, emit);
            } catch (IOException e) {
                throw new AiProvider.Unavailable("模型数据流中断");
            }
        });
    }

    static String decode(BufferedReader reader, boolean ollama, Consumer<String> emit) throws IOException {
        var complete = new StringBuilder();
        var event = new StringBuilder();
        boolean ended = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (!ollama) {
                if (line.startsWith("data:")) event.append(line.substring(5).stripLeading()).append('\n');
                if (!line.isEmpty() || event.isEmpty()) continue;
                line = event.toString().trim();
                event.setLength(0);
                if ("[DONE]".equals(line)) { ended = true; break; }
            }
            if (line.isBlank()) continue;
            var data = JSON.readTree(line);
            var choice = data.path("choices").path(0);
            String reason = (ollama ? data.path("done_reason") : choice.path("finish_reason")).asText("");
            if (data.hasNonNull("error") || !reason.isBlank() && !"stop".equals(reason))
                throw new AiProvider.Unavailable("模型未生成完整回复");
            String value = (ollama ? data.path("message") : choice.path("delta")).path("content").asText("");
            if (!value.isEmpty()) {
                complete.append(value);
                emit.accept(value);
            }
            if (ollama && data.path("done").asBoolean()) { ended = true; break; }
        }
        if (!ended || complete.toString().isBlank()) throw new AiProvider.Unavailable("未收到完整回复");
        return complete.toString().trim();
    }

    private AiStreamReader() {}
}
