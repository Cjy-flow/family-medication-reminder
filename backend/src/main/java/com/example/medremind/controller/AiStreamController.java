package com.example.medremind.controller;

import com.example.medremind.ai.AiConversationService;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

@RestController
@RequestMapping("/api/v1/ai/ask")
public class AiStreamController {
    private final AiConversationService conversations;
    private final ObjectMapper json;

    public AiStreamController(AiConversationService conversations, ObjectMapper json) {
        this.conversations = conversations;
        this.json = json;
    }

    @PostMapping(value="/page/stream", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public void page(@AuthenticationPrincipal User user, @Valid @RequestBody AiDtos.PageQuestion page,
                     HttpServletResponse response) {
        var question = new AiDtos.AskRequest(page.question(), page.profileId(), null, page.imageId());
        stream(response, send -> conversations.stream(user, question, page.page(), send));
    }

    @PostMapping(value="/stream", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public void consult(@AuthenticationPrincipal User user, @Valid @RequestBody AiDtos.AskRequest question,
                        HttpServletResponse response) {
        if (question.profileId()==null || question.profileId().isBlank()) {
            throw new BusinessException("PROFILE_REQUIRED", "请选择当前档案", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        // 悬浮窗与 AI 助手页共用历史会话：传入 conversationId 时可接着该会话提问。
        // 归属校验由 AiConversationService.resolveConversation 完成（本人、当前档案、ACTIVE）。
        stream(response, send -> conversations.stream(user, question, null, send));
    }

    private void stream(HttpServletResponse response, Function<Consumer<String>,AiDtos.AskResponse> call) {
        response.setContentType("text/event-stream;charset=UTF-8");
        response.setHeader("Cache-Control","no-store, no-transform");
        response.setHeader("X-Accel-Buffering","no");
        try {
            AiDtos.AskResponse result = call.apply(text -> write(response,"delta",Map.of("content",text)));
            if (result.refusal()) {
                String code = result.refusalReason();
                if (code == null || Set.of("MODEL_UNAVAILABLE","CONTEXT_ERROR","NOT_AUTHORIZED").contains(code)) {
                    write(response,"error",Map.of("code",code == null ? "AI_ERROR" : code));
                    return;
                }
                write(response,"delta",Map.of("content",result.answer()));
            }
            // 事务已经提交，才允许客户端视作完整回复。
            write(response,"done",Map.of("conversationId",result.conversationId()==null?"":result.conversationId()));
        } catch (BusinessException e) {
            write(response,"error",Map.of("code",e.getCode()));
        } catch (UncheckedIOException ignored) {
            // 客户端已关闭请求。
        } catch (RuntimeException e) {
            write(response,"error",Map.of("code","AI_ERROR"));
        }
    }

    private void write(HttpServletResponse response, String event, Map<String,String> value) {
        try {
            var out = response.getOutputStream();
            out.write(("event: "+event+"\ndata: "+json.writeValueAsString(value)+"\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
