package com.example.medremind.ai;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 受控问答编排。执行顺序固定为：
 * 鉴权（由 Spring Security 完成）→ 图片归属校验 → 安全边界拒答 → 授权数据检索 → 模型调用 → 落库与审计。
 * 模型只返回文本，任何写入业务数据的动作都不在这里发生。
 */
@Service
public class AiConversationService {
    private static final Logger log = LoggerFactory.getLogger(AiConversationService.class);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** 单张图片上限：与计划识别的图片约束一致，容器层 8MB 兜底 */
    private static final int MAX_IMAGE_BYTES = 6 * 1024 * 1024;
    /** 图片上传后 24 小时内才能随问题发送，防止旧图被反复引用 */
    private static final int IMAGE_TTL_HOURS = 24;
    /** 每小时上传上限：图片是成本与滥用的大头，比计划识别略宽松 */
    private static final int IMAGE_HOURLY_LIMIT = 40;

    /** 只带图不说话时的默认问法：仍受安全边界与"只转述授权资料"约束 */
    private static final String DEFAULT_IMAGE_QUESTION = "请解读这张图片中与用药相关的信息，并结合我的授权资料说明。";

    private final JdbcTemplate jdbc;
    private final AiProvider provider;
    private final AiVisionClient visionClient;
    private final AiAuthorizedContextRepository contextRepository;
    private final ObjectMapper objectMapper;

    public AiConversationService(JdbcTemplate jdbc, AiProvider provider, AiVisionClient visionClient,
                                 AiAuthorizedContextRepository contextRepository, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.provider = provider;
        this.visionClient = visionClient;
        this.contextRepository = contextRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public AiDtos.AskResponse ask(User user, AiDtos.AskRequest request) {
        return answer(user, request, null, null);
    }

    @Transactional
    public AiDtos.AskResponse askPage(User user, AiDtos.PageQuestion request) {
        return answer(user, new AiDtos.AskRequest(request.question(), request.profileId(), null, request.imageId()),
            Objects.requireNonNull(request.page()), null);
    }

    @Transactional
    public AiDtos.AskResponse stream(User user, AiDtos.AskRequest request, AiDtos.HelpPage page,
                                    java.util.function.Consumer<String> emit) {
        return answer(user, request, page, emit);
    }

    private AiDtos.AskResponse answer(User user, AiDtos.AskRequest request, AiDtos.HelpPage page,
                                      java.util.function.Consumer<String> emit) {
        String question = request.question() == null ? "" : request.question().trim();
        String imageId = request.imageId() == null || request.imageId().isBlank() ? null : request.imageId().trim();
        if (question.isEmpty() && imageId == null) {
            throw new BusinessException("QUESTION_REQUIRED", "请描述你想了解的问题", HttpStatus.BAD_REQUEST);
        }

        // 0) 图片归属校验：不属于本人的图、过期图一律按"请重新上传"处理。
        //    状态用 410 而不是 404——前端把 404/405/501 约定为"接口未实现"并降级演示模式。
        byte[] image = null;
        String imageMime = null;
        if (imageId != null) {
            AiDtos.ImageValue value = loadImage(user, imageId);
            image = value.bytes();
            imageMime = value.mime();
        }
        if (question.isEmpty()) question = DEFAULT_IMAGE_QUESTION;

        String requestedProfileId = request.profileId();
        if (request.conversationId() != null && !request.conversationId().isBlank()) {
            List<String> profiles = jdbc.queryForList(
                "SELECT profile_id FROM ai_conversations WHERE id = ? AND requester_id = ? AND status = 'ACTIVE'",
                String.class, request.conversationId(), user.getId());
            if (profiles.isEmpty() || (requestedProfileId != null && !requestedProfileId.isBlank()
                && !requestedProfileId.equals(profiles.get(0)))) {
                throw new BusinessException("CONVERSATION_NOT_FOUND", "当前对话已不可用，请点击「新建对话」后重新提问", HttpStatus.CONFLICT);
            }
            requestedProfileId = profiles.get(0);
        }

        // 1) 安全边界：命中直接拒答，不调用模型
        if (AiSafetyRules.mustRefuse(question)) {
            audit(user, "AI_ASK", null, "DENIED", Map.of("reason", "OUT_OF_SCOPE"));
            return refusal("OUT_OF_SCOPE", AiSafetyRules.REFUSAL_TEXT);
        }

        /*
         * 1.5) 带图提问走视觉模型：未配置就在检索授权数据之前明确拒答。
         * 图片没有文本兜底——硬用文本模型答等于无视照片，比拒答更糟；
         * 放在授权检索之前也省掉一次注定要被拒答的数据库查询。
         */
        if (image != null && !visionClient.available()) {
            audit(user, "AI_ASK", null, "DENIED", Map.of("reason", "IMAGE_NOT_CONFIGURED", "withImage", true));
            return refusal("IMAGE_NOT_CONFIGURED",
                "图片问答尚未配置：请在后端设置 AI_VISION_MODEL（当前项目使用 deepseek-flash），并确认 API Key 可调用该视觉模型。配置前系统不会用文本模型硬答图片。");
        }

        // 2) 授权数据检索（只取当前账号被授权、且已审核的来源）
        AiAuthorizedContextRepository.AuthorizedContext context;
        try {
            if (page != null) {
                context = contextRepository.pageHelp(user, requestedProfileId, page);
            } else {
                context = AiAuthorizedContextRepository.isHistoryQuestion(question)
                    ? contextRepository.loadHistorical(user, requestedProfileId, question)
                    : contextRepository.load(user.getId(), requestedProfileId, question);
            }
        } catch (Exception e) {
            log.error("检索授权数据失败 type={}", e.getClass().getSimpleName());
            audit(user, "AI_ASK", null, "FAILED", Map.of("reason", "CONTEXT_ERROR"));
            return refusal("CONTEXT_ERROR", AiSafetyRules.PROMPT_FAILURE_TEXT);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        // 聊天正文仅保存在本人对话中，审计只记录操作元数据。
        summary.put("questionLength", question.length());
        summary.put("withImage", image != null);
        summary.put("profileId", context.profile() == null ? null : context.profile().id());
        summary.put("provider", provider.code());

        // 3) 没有任何已审核资料时不调用模型，避免用模型常识编造
        if (!context.hasData()) {
            String text = switch (String.valueOf(context.reason())) {
                // 不区分"不存在"与"无权限"，避免泄露档案是否存在（与业务模块的统一无权限响应一致）
                case "NOT_AUTHORIZED" -> "该用药档案不存在或你没有访问权限，本系统不会使用他人档案的数据作答。";
                case "NO_HISTORY" -> "当前授权档案中未找到匹配的过往用药计划。你可以在提醒页的过往计划中查找，或补充药名和计划编号。";
                case "NO_PROFILE" -> "你还没有被授权的用药档案，系统也没有可依据的已审核资料，暂时无法回答。";
                default -> AiSafetyRules.NO_DATA_TEXT;
            };
            summary.put("reason", String.valueOf(context.reason()));
            audit(user, "AI_ASK", summary.get("profileId") == null ? null : String.valueOf(summary.get("profileId")), "DENIED", summary);
            return refusal(context.reason(), text);
        }

        // 3.1) 纯文本提问按原 provider 判定（带图时上面已经确认视觉模型可用）
        if (image == null && !provider.available()) {
            summary.put("reason", "MODEL_UNAVAILABLE");
            audit(user, "AI_ASK", summary.get("profileId") == null ? null : String.valueOf(summary.get("profileId")), "FAILED", summary);
            return refusal("MODEL_UNAVAILABLE", AiSafetyRules.NO_MODEL_TEXT);
        }

        // 4) 调用模型（只把授权片段作为提示词；带图时由视觉模型一并读图）
        String answer;
        try {
            if (image != null) {
                answer = visionClient.complete(AiSafetyRules.visionSystemPrompt(),
                    AiSafetyRules.userPrompt(question, context.digest()), image, imageMime);
                // 视觉接口一次返回完整答复，仍按 SSE 协议输出，再由控制器写 done。
                if (emit != null) emit.accept(answer);
            } else {
                String system = AiSafetyRules.systemPrompt();
                if (page != null) system += "本次仅解释当前页面操作，未读取任何表单或个人资料。不得声称已执行任何操作。";
                String prompt = AiSafetyRules.userPrompt(question, context.digest());
                answer = emit == null ? provider.complete(system, prompt) : provider.stream(system, prompt, emit);
            }
        } catch (AiProvider.Unavailable e) {
            log.warn("模型调用失败 actor={} 原因={}", user.getId(), e.getClass().getSimpleName());
            summary.put("reason", "MODEL_UNAVAILABLE");
            audit(user, "AI_ASK", summary.get("profileId") == null ? null : String.valueOf(summary.get("profileId")), "FAILED", summary);
            return refusal("MODEL_UNAVAILABLE", (image != null ? "图片问答" : "模型") + "暂时不可用，请稍后重试。本系统不会使用模型常识兜底作答。");
        }

        // 页面问答只回答当前页面用法，不写入历史；悬浮窗默认走档案咨询（page == null），
        // 与智能问答页共用同一套会话/消息落库，可在浮窗历史中继续提问。
        if (page != null || context.profile() == null) {
            summary.put("reason", page == null ? "LEAFLET_ONLY" : "PAGE_HELP_" + page.name());
            summary.put("citationCount", context.citations().size());
            audit(user, "AI_ASK", context.profile() == null ? null : context.profile().id(), "SUCCESS", summary);
            return new AiDtos.AskResponse(null, null, answer, false, null, toViews(context.citations()), null);
        }

        // 5) 落库：对话、消息、来源、引用与审计
        String conversationId = resolveConversation(user, request.conversationId(), context.profile().id());
        jdbc.update("INSERT INTO ai_messages (id, conversation_id, role, content, refusal_reason, image_id, created_at) VALUES (?,?,?,?,NULL,?,NOW())",
            UUID.randomUUID().toString(), conversationId, "USER", question, imageId);
        String aiMessageId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_messages (id, conversation_id, role, content, refusal_reason, created_at) VALUES (?,?,?,?,NULL,NOW())",
            aiMessageId, conversationId, "ASSISTANT", answer);

        List<AiDtos.CitationView> citations = persistCitations(aiMessageId, context.citations());
        summary.put("conversationId", conversationId);
        summary.put("citationCount", citations.size());
        audit(user, "AI_ASK", context.profile().id(), "SUCCESS", summary);

        return new AiDtos.AskResponse(conversationId, aiMessageId, answer, false, null, citations, null);
    }

    // 浮窗指定档案时沿用问答的可访问范围。独立问答页未指定档案，沿用个人历史列表。
    private void checkHistoryScope(User user, String profileId) {
        if (profileId != null && !contextRepository.canConsult(user.getId(), profileId)) {
            throw new BusinessException("NOT_AUTHORIZED", "档案不可用或授权已失效，请重新选择档案", HttpStatus.FORBIDDEN);
        }
    }

    public List<AiDtos.ConversationSummary> listConversations(User user, String profileId) {
        checkHistoryScope(user, profileId);
        String sql = """
            SELECT c.id, c.profile_id, c.status, c.created_at, c.pinned_at, p.display_name AS profile_name,
                   (SELECT COUNT(*) FROM ai_messages m WHERE m.conversation_id = c.id) AS message_count,
                   COALESCE(c.title, (SELECT LEFT(m.content, 40) FROM ai_messages m
                     WHERE m.conversation_id = c.id AND m.role = 'USER'
                     ORDER BY m.created_at, m.id LIMIT 1)) AS title
              FROM ai_conversations c
              LEFT JOIN medication_profiles p ON p.id = c.profile_id
             WHERE c.requester_id = ?
               AND (? IS NULL OR (c.profile_id = ? AND c.status = 'ACTIVE'))
             ORDER BY CASE WHEN c.pinned_at IS NULL THEN 1 ELSE 0 END, c.pinned_at DESC, c.created_at DESC
             LIMIT 20
            """;
        /*
         * 标题优先用用户改过的 c.title，没改过才回退到"第一条用户提问"。
         * 这既保留了改名能力，也不要求每段对话都必须先起名才能显示。
         *
         * 置顶用 pinned_at 排序：置顶组在最前，组内按置顶时间倒序；
         * 未置顶的仍按创建时间倒序。前端还会把置顶项单独归到「置顶」分组。
         */
        return jdbc.query(sql, (rs, index) -> new AiDtos.ConversationSummary(
            rs.getString("id"),
            rs.getString("profile_id"),
            rs.getString("profile_name"),
            rs.getString("status"),
            toIso(rs.getTimestamp("created_at").toLocalDateTime()),
            rs.getInt("message_count"),
            rs.getString("title"),
            rs.getTimestamp("pinned_at") != null), user.getId(), profileId, profileId)
            .stream().filter(c -> profileId != null || c.profileId()==null ||
                contextRepository.canConsult(user.getId(),c.profileId())).toList();
    }

    public AiDtos.ConversationDetail getConversation(User user, String conversationId, String profileId) {
        checkHistoryScope(user, profileId);
        List<Map<String, Object>> conversations = jdbc.queryForList(
            """
            SELECT c.id, c.profile_id, c.status, c.created_at, p.display_name AS profile_name
              FROM ai_conversations c
              LEFT JOIN medication_profiles p ON p.id = c.profile_id
             WHERE c.id = ? AND c.requester_id = ?
               AND (? IS NULL OR (c.profile_id = ? AND c.status = 'ACTIVE'))
            """, conversationId, user.getId(), profileId, profileId);
        if (conversations.isEmpty()) {
            throw new BusinessException("CONVERSATION_NOT_FOUND", "对话不存在或无权查看", HttpStatus.NOT_FOUND);
        }
        Map<String, Object> conversation = conversations.get(0);
        if (profileId==null) checkHistoryScope(user, java.util.Objects.toString(conversation.get("profile_id"),null));
        /*
         * 同一秒内必须有一个确定的次序，否则问答会前后颠倒。
         *
         * ai_messages.created_at 是 DATETIME（秒级精度，没有小数位），而一次问答几乎必然
         * 落在同一秒里，于是 created_at 全部相等；原来兜底排的是 id，而 id 是随机 UUID——
         * 随机 UUID 排出来的就是随机顺序，**问句会跑到回答下面**。
         *
         * 这里用 role 兜底：同一时刻里 USER 一定在 ASSISTANT 之前，
         * 因为回答是对提问的回应。这依赖的是真实因果关系，不是一个碰巧稳定的排序键。
         * 局限：同一秒内的两条同角色消息仍然无法区分（例如连问两句），但有先后语义的
         * 问答对不会错位。要彻底解决需要给消息表加一个单调递增的列（或把 created_at 改成带毫秒）。
         */
        List<AiDtos.MessageView> messages = jdbc.query(
            """
            SELECT id, role, content, refusal_reason, image_id, created_at
              FROM ai_messages
             WHERE conversation_id = ?
             ORDER BY created_at, CASE WHEN role = 'USER' THEN 0 ELSE 1 END
            """,
            (rs, index) -> new AiDtos.MessageView(
                rs.getString("id"),
                rs.getString("role"),
                rs.getString("content"),
                rs.getString("refusal_reason"),
                toIso(rs.getTimestamp("created_at").toLocalDateTime()),
                citationsOf(rs.getString("id")),
                rs.getString("image_id")), conversationId);

        return new AiDtos.ConversationDetail(
            String.valueOf(conversation.get("id")),
            conversation.get("profile_id") == null ? null : String.valueOf(conversation.get("profile_id")),
            conversation.get("profile_name") == null ? null : String.valueOf(conversation.get("profile_name")),
            String.valueOf(conversation.get("status")),
            toIso(createdAtOf(conversation.get("created_at"))),
            messages);
    }

    /**
     * 批量删除本人发起的对话。
     *
     * 用户要能自己清理聊天记录，这是数据自主的一部分。删除是物理删除：
     * 对话、消息、引用一起清掉，不留下可被再次读出的正文。
     *
     * 审计日志不在这里删——它记录的是"谁在什么时候删了几段对话"，与聊天正文无关，
     * 属于另一套留痕要求，删掉反而会让删除动作本身失去可追溯性。
     *
     * 不属于本人的 id 静默跳过：勾选列表里可能混进过期或伪造的 id，
     * 为一个无权删除的条目让整批失败，只会让用户反复重试、最后还是删不掉。
     */
    @Transactional
    public AiDtos.DeleteConversationsResponse deleteConversations(User user, AiDtos.DeleteConversationsRequest request) {
        List<String> ids = request.ids().stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(id -> !id.isEmpty())
            .distinct()
            .limit(50)
            .toList();
        if (ids.isEmpty()) return new AiDtos.DeleteConversationsResponse(0, List.of());

        List<Object> ownedArgs = new ArrayList<>(ids);
        ownedArgs.add(user.getId());
        List<String> owned = jdbc.queryForList(
            "SELECT id FROM ai_conversations WHERE id IN (" + placeholders(ids.size()) + ") AND requester_id = ?",
            String.class, ownedArgs.toArray());
        if (owned.isEmpty()) return new AiDtos.DeleteConversationsResponse(0, List.of());

        String ownedMarks = placeholders(owned.size());
        // 先记下引用来源：删掉 ai_citations 之后就查不到 source_id 了
        List<String> sourceIds = jdbc.queryForList(
            "SELECT c.source_id FROM ai_citations c JOIN ai_messages m ON m.id = c.ai_message_id "
                + "WHERE m.conversation_id IN (" + ownedMarks + ")",
            String.class, owned.toArray());
        // 消息删掉前先记下它们引用的图片：image_id 没有外键，清理靠这里显式完成
        List<String> imageIds = jdbc.queryForList(
            "SELECT DISTINCT image_id FROM ai_messages WHERE conversation_id IN ("
                + ownedMarks + ") AND image_id IS NOT NULL",
            String.class, owned.toArray());

        // 外键顺序：引用 → 消息 → 对话
        jdbc.update("DELETE FROM ai_citations WHERE ai_message_id IN ("
            + "SELECT id FROM ai_messages WHERE conversation_id IN (" + ownedMarks + "))", owned.toArray());
        jdbc.update("DELETE FROM ai_messages WHERE conversation_id IN (" + ownedMarks + ")", owned.toArray());
        // 图片只被消息引用：不再被任何消息挂着的图片一并物理删除（别的对话可能还在用同一张图）
        if (!imageIds.isEmpty()) {
            jdbc.update("DELETE FROM ai_images WHERE id IN (" + placeholders(imageIds.size()) + ")"
                + " AND NOT EXISTS (SELECT 1 FROM ai_messages m WHERE m.image_id = ai_images.id)", imageIds.toArray());
        }
        List<Object> conversationArgs = new ArrayList<>(owned);
        conversationArgs.add(user.getId());
        jdbc.update("DELETE FROM ai_conversations WHERE id IN (" + ownedMarks + ") AND requester_id = ?",
            conversationArgs.toArray());

        // 同一来源可能被别的对话引用，只清理已经没人引用的那些
        if (!sourceIds.isEmpty()) {
            jdbc.update("DELETE FROM ai_sources WHERE id IN (" + placeholders(sourceIds.size()) + ")"
                + " AND id NOT IN (SELECT source_id FROM ai_citations)", sourceIds.toArray());
        }

        audit(user, "AI_CONVERSATION_DELETE", null, "SUCCESS", Map.of("count", owned.size()));
        return new AiDtos.DeleteConversationsResponse(owned.size(), owned);
    }

    /**
     * 修改对话名称。只允许改本人名下的对话；
     * 名称按用户输入原样保存，列表优先展示它，清空则不调用这个接口（由前端校验拦住）。
     */
    @Transactional
    public void renameConversation(User user, String conversationId, AiDtos.RenameConversationRequest request) {
        String title = request.title().trim();
        int updated = jdbc.update("UPDATE ai_conversations SET title = ? WHERE id = ? AND requester_id = ?",
            title, conversationId, user.getId());
        if (updated == 0) {
            throw new BusinessException("CONVERSATION_NOT_FOUND", "对话不存在或无权修改", HttpStatus.NOT_FOUND);
        }
        // 名称本身可能包含病情描述，审计只记长度，不记正文
        audit(user, "AI_CONVERSATION_RENAME", conversationId, "SUCCESS", Map.of("titleLength", title.length()));
    }

    /**
     * 置顶 / 取消置顶。
     * 置顶只影响列表顺序，不改变消息内容与时间；取消时把 pinned_at 置空即可回到日期分组。
     */
    @Transactional
    public void pinConversation(User user, String conversationId, AiDtos.PinConversationRequest request) {
        int updated = request.pinned()
            ? jdbc.update("UPDATE ai_conversations SET pinned_at = NOW() WHERE id = ? AND requester_id = ?",
                conversationId, user.getId())
            : jdbc.update("UPDATE ai_conversations SET pinned_at = NULL WHERE id = ? AND requester_id = ?",
                conversationId, user.getId());
        if (updated == 0) {
            throw new BusinessException("CONVERSATION_NOT_FOUND", "对话不存在或无权修改", HttpStatus.NOT_FOUND);
        }
        audit(user, "AI_CONVERSATION_PIN", conversationId, "SUCCESS", Map.of("pinned", request.pinned()));
    }

    /**
     * 用户确认问答建议。设计约束：模型不写业务数据，
     * 因此这里只做记录并返回跳转地址，提醒最终由普通提醒表单接口落库。
     */
    @Transactional
    public AiDtos.ApplyResponse applySuggestion(User user, String suggestionId, AiDtos.ApplyRequest request) {
        Integer owned = jdbc.queryForObject("""
            SELECT COUNT(*) FROM ai_messages m JOIN ai_conversations c ON c.id = m.conversation_id
             WHERE m.id = ? AND m.role = 'ASSISTANT' AND c.requester_id = ? AND c.status = 'ACTIVE'
            """, Integer.class, suggestionId, user.getId());
        if (owned == null || owned == 0) {
            throw new BusinessException("SUGGESTION_NOT_FOUND", "建议不存在或无权使用", HttpStatus.NOT_FOUND);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("suggestionId", suggestionId);
        summary.put("redirect", "/reminders/new");
        audit(user, "AI_SUGGESTION_APPLY", suggestionId, "SUCCESS", summary);
        return new AiDtos.ApplyResponse(suggestionId, true, "/reminders/new",
            request == null || request.prefill() == null ? Map.of() : request.prefill());
    }

    /**
     * 适配 created_at 的实际取值类型。
     *
     * 原实现直接强转 java.sql.Timestamp，而驱动 8.x 对 DATETIME 列返回的是 java.time.LocalDateTime，
     * 于是"查到了数据"这一支抛 ClassCastException → 接口 500，而"查不到"那一支是正常的 404。
     * 结果就是：**只有能打开的历史对话才报错，打不开的反而是正常提示**，
     * 看起来像随机故障，而从代码上看那行强转毫无问题。
     *
     * 这里按类型分支处理；遇到第三种类型直接抛出带类型名的异常，
     * 免得下次又变成一句没有线索的 500。
     */
    private static java.time.LocalDateTime createdAtOf(Object value) {
        if (value instanceof java.time.LocalDateTime localDateTime) return localDateTime;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime();
        throw new IllegalStateException("无法识别的 created_at 取值类型: "
            + (value == null ? "null" : value.getClass().getName()));
    }

    private List<AiDtos.CitationView> citationsOf(String messageId) {
        String sql = """
            SELECT c.id, s.source_type, s.source_title, s.source_version, s.reviewer_name, c.excerpt
              FROM ai_citations c
              JOIN ai_sources s ON s.id = c.source_id
             WHERE c.ai_message_id = ?
             ORDER BY c.created_at
            """;
        return jdbc.query(sql, (rs, index) -> new AiDtos.CitationView(
            rs.getString("id"),
            rs.getString("source_type"),
            rs.getString("source_title"),
            rs.getString("source_version"),
            rs.getString("reviewer_name"),
            rs.getString("excerpt")), messageId);
    }

    private List<AiDtos.CitationView> persistCitations(String aiMessageId, List<AiAuthorizedContextRepository.Citation> sources) {
        List<AiDtos.CitationView> views = new ArrayList<>();
        for (AiAuthorizedContextRepository.Citation source : sources) {
            String sourceId = UUID.randomUUID().toString();
            jdbc.update("""
                INSERT INTO ai_sources (id, source_type, source_title, source_version, reviewer_name, institution_name, source_ref_id, published_at)
                VALUES (?,?,?,?,?,?,?,NOW())
                """, sourceId, source.sourceType(), truncate(source.sourceTitle(), 200), truncate(source.sourceVersion(), 64),
                truncate(source.reviewerName(), 100), truncate(source.institutionName(), 160), source.sourceRefId());
            String citationId = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO ai_citations (id, ai_message_id, source_id, excerpt, created_at) VALUES (?,?,?,?,NOW())",
                citationId, aiMessageId, sourceId, truncate(source.excerpt(), 1000));
            views.add(new AiDtos.CitationView(citationId, source.sourceType(), source.sourceTitle(),
                source.sourceVersion(), source.reviewerName(), source.excerpt()));
        }
        return views;
    }

    /** 未落库的引用视图（公共说明书回答不写 ai_citations，因此没有数据库 id） */
    private List<AiDtos.CitationView> toViews(List<AiAuthorizedContextRepository.Citation> sources) {
        List<AiDtos.CitationView> views = new ArrayList<>();
        for (AiAuthorizedContextRepository.Citation source : sources) {
            views.add(new AiDtos.CitationView(null, source.sourceType(), source.sourceTitle(),
                source.sourceVersion(), source.reviewerName(), source.excerpt()));
        }
        return views;
    }

    /**
     * 定位本次提问所属的对话。
     *
     * 只有客户端明确没给对话 id 时才新建——也就是"本次会话的第一句提问"，
     * 或"用户刚点了新建对话"。这两种情况下前端本来就会不带 id 发起请求。
     *
     * 给了 id 却查不到（被删了 / 不属于本人 / 已关闭）时**不再静默另开一段**：
     * 那正是"话题无缘无故被切换"的来源——前端拿到新的 conversationId 后会顺手记住它，
     * 于是后续提问全部落进一段用户从未创建过的对话里，而他完全不知道发生过什么。
     * 这里改成明确报错，把"要不要新建"的决定权交回用户。
     *
     * 用 409 而不是 404：前端约定「404/405/501 表示接口尚未实现」并据此降级为演示数据
     * （见 frontend/src/api/request.js），用 404 会被误报成"该功能尚未实现"。
     */
    private String resolveConversation(User user, String conversationId, String profileId) {
        if (conversationId != null && !conversationId.isBlank()) {
            List<String> existing = jdbc.queryForList(
                "SELECT id FROM ai_conversations WHERE id = ? AND requester_id = ? AND profile_id = ? AND status = 'ACTIVE'",
                String.class, conversationId, user.getId(), profileId);
            if (!existing.isEmpty()) return existing.get(0);
            throw new BusinessException("CONVERSATION_NOT_FOUND",
                "当前对话已不可用，请点击「新建对话」后重新提问", HttpStatus.CONFLICT);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_conversations (id, profile_id, requester_id, provider, status, created_at) VALUES (?,?,?,?, 'ACTIVE', NOW())",
            id, profileId, user.getId(), provider.code());
        return id;
    }

    private AiDtos.AskResponse refusal(String reason, String text) {
        return new AiDtos.AskResponse(null, null, text, true, reason, List.of(), null);
    }

    /**
     * 保存一张随问随传的图片。
     *
     * 上传与提问拆成两步：用户先在输入条上看到缩略图、确认内容，发送时才带 imageId 提问——
     * 和"先编辑文字再发送"是同一种节奏，也避免"拍完立刻发出去"的误触。
     *
     * 校验与计划识别的图片一致：6MB 内的 JPG/PNG/WEBP，按文件头识别类型而不是信文件名；
     * 另加每小时上传上限，图片是调用成本与滥用风险的大头。
     */
    @Transactional
    public AiDtos.ImageUploadResponse storeImage(User user, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("IMAGE_REQUIRED", "请选择要上传的图片", HttpStatus.BAD_REQUEST);
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            throw new BusinessException("IMAGE_TOO_LARGE", "图片不能超过 6MB，请压缩后重试", HttpStatus.BAD_REQUEST);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException("IMAGE_READ_FAILED", "图片读取失败，请重试", HttpStatus.BAD_REQUEST);
        }
        String mime = detectImageMime(bytes);
        if (mime == null) {
            throw new BusinessException("IMAGE_UNSUPPORTED", "仅支持 JPG、PNG 或 WEBP 图片", HttpStatus.BAD_REQUEST);
        }
        Integer recent = jdbc.queryForObject(
            "SELECT COUNT(*) FROM ai_images WHERE owner_id = ? AND created_at > ?",
            Integer.class, user.getId(), Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        if (recent != null && recent >= IMAGE_HOURLY_LIMIT) {
            throw new BusinessException("AI_IMAGE_LIMIT", "上传太频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_images (id, owner_id, image_data, image_mime, byte_size, created_at) VALUES (?,?,?,?,?,NOW())",
            id, user.getId(), bytes, mime, bytes.length);
        // 审计只记大小，不记图片内容
        audit(user, "AI_IMAGE_UPLOAD", id, "SUCCESS", Map.of("size", bytes.length));
        return new AiDtos.ImageUploadResponse(id);
    }

    /**
     * 读取图片字节，仅供图片所有者本人。
     *
     * 不存在、非本人、超过 24 小时一律同一个错误——不区分"没有"与"无权"，
     * 避免拿图片 id 试探别人的上传记录。状态用 410：404 会被前端当作接口未实现而降级演示模式。
     */
    public AiDtos.ImageValue loadImage(User user, String imageId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT owner_id, image_data, image_mime, created_at FROM ai_images WHERE id = ?", imageId);
        boolean usable = false;
        byte[] bytes = null;
        String mime = null;
        if (!rows.isEmpty()) {
            Map<String, Object> row = rows.get(0);
            Object data = row.get("image_data");
            bytes = data instanceof byte[] buffer ? buffer : null;
            mime = row.get("image_mime") == null ? null : row.get("image_mime").toString();
            Object createdAt = row.get("created_at");
            LocalDateTime at = createdAt instanceof java.sql.Timestamp ts ? ts.toLocalDateTime()
                : createdAt instanceof LocalDateTime ldt ? ldt : null;
            usable = user.getId().equals(String.valueOf(row.get("owner_id")))
                && bytes != null && mime != null
                && at != null && at.plusHours(IMAGE_TTL_HOURS).isAfter(LocalDateTime.now());
        }
        if (!usable) {
            throw new BusinessException("IMAGE_UNAVAILABLE", "图片不存在、已过期或无权使用，请重新拍照上传", HttpStatus.GONE);
        }
        return new AiDtos.ImageValue(bytes, mime);
    }

    /** 按文件头判断图片类型（与 PlanImportService.readImage 的白名单一致），不信任客户端声明的类型 */
    private static String detectImageMime(byte[] bytes) {
        if (bytes == null || bytes.length < 12) return null;
        if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) return "image/jpeg";
        if (Arrays.equals(Arrays.copyOf(bytes, 8), new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10})) return "image/png";
        if (new String(bytes, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
            && new String(bytes, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return "image/webp";
        return null;
    }

    private void audit(User user, String action, String resourceId, String result, Map<String, Object> summary) {
        String json;
        try {
            json = objectMapper.writeValueAsString(summary);
        } catch (Exception e) {
            json = null;
        }
        String role = user.getRoles().stream().map(Role::getCode).sorted().findFirst().orElse("USER");
        jdbc.update("""
            INSERT INTO audit_logs (id, actor_id, actor_role, action, resource_type, resource_id, request_id, result, summary, created_at)
            VALUES (?,?,?,?,?,?,?,?,?,NOW())
            """, UUID.randomUUID().toString(), user.getId(), role, action, "AI_CONVERSATION", resourceId,
            UUID.randomUUID().toString(), result, json);
    }

    private String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 生成 IN (?,?,?) 里的占位符串，数量由调用方保证已做上限校验 */
    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private String toIso(LocalDateTime time) {
        return time == null ? null : time.format(ISO);
    }
}
