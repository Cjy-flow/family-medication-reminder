package com.example.medremind.controller;

import com.example.medremind.ai.AiConversationService;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.service.AiSpeechService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** 受控 AI 问答接口。路径与 docs/api-contract.md 保持一致，全部需要登录。 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiController {
    private final AiConversationService conversations;
    private final AiSpeechService speech;

    public AiController(AiConversationService conversations, AiSpeechService speech) {
        this.conversations = conversations;
        this.speech = speech;
    }

    @PostMapping("/ask")
    public AiDtos.AskResponse ask(@AuthenticationPrincipal User user, @Valid @RequestBody AiDtos.AskRequest request) {
        return conversations.ask(user, request);
    }

    // 单独的请求路径让旧版服务端明确拒绝页面问答，避免误走默认本人档案检索。
    @PostMapping("/ask/page")
    public AiDtos.AskResponse askPage(@AuthenticationPrincipal User user, @Valid @RequestBody AiDtos.PageQuestion request) {
        return conversations.askPage(user, request);
    }

    /**
     * 上传随问随传的图片（multipart，字段名 file），返回 imageId。
     *
     * 上传与提问拆开而不是做成一个大 multipart 问答接口：
     * 拍完照要先进输入条当附件、可撤下重拍，发送动作仍然走同一个 JSON ask 契约。
     */
    @PostMapping(value = "/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AiDtos.ImageUploadResponse uploadImage(@AuthenticationPrincipal User user,
                                                  @RequestPart("file") MultipartFile file) {
        return conversations.storeImage(user, file);
    }

    /** 读取本人上传的图片（历史消息渲染用）；越权/过期统一 410，详见 loadImage */
    @GetMapping("/images/{id}")
    public ResponseEntity<byte[]> image(@AuthenticationPrincipal User user, @PathVariable String id) {
        AiDtos.ImageValue value = conversations.loadImage(user, id);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(value.mime()))
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(value.bytes());
    }

    /**
     * 语音转文字（multipart，字段名 file）。
     *
     * 独立于 ask：先把录音转成文字回填输入框，用户核对后再发送。
     * 不自动提交，避免识别错误被当成用户本人的提问写进对话。
     */
    @PostMapping(value = "/transcriptions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AiDtos.TranscriptResponse transcribe(@AuthenticationPrincipal User user,
                                                @RequestPart("file") MultipartFile file) {
        return speech.transcribe(user, file);
    }

    @GetMapping("/conversations")
    public List<AiDtos.ConversationSummary> conversations(@AuthenticationPrincipal User user,
        @RequestParam(required = false) String profileId) {
        return conversations.listConversations(user, profileId);
    }

    @GetMapping("/conversations/{id}")
    public AiDtos.ConversationDetail conversation(@AuthenticationPrincipal User user, @PathVariable String id,
        @RequestParam(required = false) String profileId) {
        return conversations.getConversation(user, id, profileId);
    }

    /**
     * 批量删除历史对话（物理删除，含消息与引用）。
     *
     * 用 POST 而不是 DELETE + body：部分代理/网关会丢掉 DELETE 的请求体，
     * 表现是"点了删除但一条没删"，且没有任何错误提示。
     */
    @PostMapping("/conversations/delete")
    public AiDtos.DeleteConversationsResponse deleteConversations(
        @AuthenticationPrincipal User user, @Valid @RequestBody AiDtos.DeleteConversationsRequest request) {
        return conversations.deleteConversations(user, request);
    }

    /** 编辑对话名称（长按菜单 → 编辑名称） */
    @PostMapping("/conversations/{id}/rename")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void renameConversation(@AuthenticationPrincipal User user, @PathVariable String id,
                                   @Valid @RequestBody AiDtos.RenameConversationRequest request) {
        conversations.renameConversation(user, id, request);
    }

    /** 置顶 / 取消置顶（长按菜单 → 置顶） */
    @PostMapping("/conversations/{id}/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void pinConversation(@AuthenticationPrincipal User user, @PathVariable String id,
                                @RequestBody AiDtos.PinConversationRequest request) {
        conversations.pinConversation(user, id, request);
    }

    @PostMapping("/suggestions/{id}/apply")
    public AiDtos.ApplyResponse apply(@AuthenticationPrincipal User user, @PathVariable String id,
                                      @RequestBody(required = false) AiDtos.ApplyRequest request) {
        return conversations.applySuggestion(user, id, request);
    }
}
