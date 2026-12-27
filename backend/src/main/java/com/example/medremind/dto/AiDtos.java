package com.example.medremind.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 受控问答的对外数据结构，字段与前端 frontend/src/api/ai.js 的约定保持一致。 */
public final class AiDtos {
    private AiDtos() { }

    /**
     * 提问请求。
     *
     * question 允许为空的前提是带了 imageId（只拍不说，由服务端补一个默认问法）；
     * 两者都空时业务层报 QUESTION_REQUIRED。
     */
    public record AskRequest(
        @Size(max = 500, message = "问题长度不能超过 500 字") String question,
        String profileId,
        String conversationId,
        String imageId) { }

    public enum HelpPage {
        HOME, REMINDERS, REMINDER_DETAIL, RECORDS, STATISTICS, CALENDAR, CHANNELS, PLANS,
        PLAN_LIST, PLAN_HISTORY, PLAN_CODE, AI, ACCOUNT, NOTIFICATIONS, SETTINGS,
        PROFILES, PROFILE_CREATE, PROFILE, MEDICINE, FAMILY, IDENTITY, PLAN
    }

    public record PageQuestion(
        @jakarta.validation.constraints.NotNull HelpPage page,
        @Size(max = 500) String question,
        @Size(max = 36) String profileId,
        @Size(max = 36) String imageId) { }

    public record CitationView(String id, String sourceType, String sourceTitle, String sourceVersion,
                               String reviewerName, String excerpt) { }

    public record SuggestionView(String id, String profileId, String medicineId, String medicineName,
                                 String dosageText, String frequencyText, List<String> times,
                                 boolean requiresProof, String notice) { }

    public record AskResponse(String conversationId, String messageId, String answer, boolean refusal,
                              String refusalReason, List<CitationView> citations, SuggestionView suggestion) { }

    /**
     * 对话摘要。
     *
     * title 取自本次对话的第一条用户提问。列表原来只下发档案名，
     * 而一个账号的对话都挂在同一个档案下——抽屉里会变成几行一模一样的名字，
     * 用户只能靠时间去猜哪条是哪条。标题不需要新列：用户自己写的第一个问题，
     * 本来就是这段对话最自然的名字。
     */
    public record ConversationSummary(String id, String profileId, String profileName, String status,
                                      String createdAt, int messageCount, String title, boolean pinned) { }

    /** 用户消息可能附带一张图片：imageId 指向 ai_images，前端经 /ai/images/{id} 取图 */
    public record MessageView(String id, String role, String content, String refusalReason,
                              String createdAt, List<CitationView> citations, String imageId) { }

    public record ConversationDetail(String id, String profileId, String profileName, String status,
                                    String createdAt, List<MessageView> messages) { }

    public record ApplyRequest(Map<String, Object> prefill) { }

    public record ApplyResponse(String suggestionId, boolean applied, String redirect, Map<String, Object> prefill) { }

    /**
     * 批量删除历史对话。
     *
     * 只允许删"本人发起"的对话；不属于本人的 id 会被静默忽略，
     * 不返回 403——否则一次勾选里混进一个旧 id，整批都会失败。
     */
    public record DeleteConversationsRequest(
        @NotEmpty(message = "请选择要删除的对话") @Size(max = 50, message = "一次最多删除 50 段对话")
        List<@NotBlank(message = "对话 id 不能为空") String> ids) { }

    public record DeleteConversationsResponse(int deleted, List<String> deletedIds) { }

    /** 编辑对话名称；留空无意义，最长 60 字与列表展示宽度匹配 */
    public record RenameConversationRequest(
        @NotBlank(message = "对话名称不能为空") @Size(max = 60, message = "对话名称不能超过 60 字") String title) { }

    /** 置顶 / 取消置顶。取消只是把 pinned_at 置空，不改变对话本身 */
    public record PinConversationRequest(boolean pinned) { }

    /** 图片上传结果：ask 请求携带这个 id 即代表"带着这张图提问" */
    public record ImageUploadResponse(String id) { }

    /**
     * 语音转写结果。
     *
     * 只回文字与时长：音频不落盘，也不返回可回放的地址——用户核对文字后
     * 仍走原来的 ask 接口提问，语音不形成第二条消息通道。
     */
    public record TranscriptResponse(String text, long durationMs) { }

    /** 读取图片的字节与类型；越权/过期/不存在统一按 GONE 处理（404 会被前端当成接口未实现） */
    public record ImageValue(byte[] bytes, String mime) { }
}
