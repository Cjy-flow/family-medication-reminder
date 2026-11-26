package com.example.medremind.service;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

/**
 * 审计日志写入。写 business 模块与 AiConversationService 共用同一张表与同一套字段。
 *
 * 为什么抽成公共服务：原本这段 INSERT 是 AiConversationService 的私有方法，
 * 其他模块要复用只能复制一份。复制出来的两份一旦字段或截断规则不一致，
 * 审计就会出现"同样的事、不同的记录形状"，事后无法统一查询。
 *
 * 约定（沿用原实现）：
 * - 与业务写入同一事务（调用方负责事务边界，本类不加 @Transactional，避免嵌套语义混乱）；
 * - summary 序列化为 JSON 存 TEXT，序列化失败时置空而不是让业务失败；
 * - actor_role 取角色排序后的第一个，便于按角色筛选审计。
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    /** summary 的截断上限，防止超长内容把审计表撑大 */
    private static final int SUMMARY_MAX_CHARS = 4000;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AuditService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void record(User user, String action, String resourceType, String resourceId,
                       String result, Map<String, Object> summary) {
        String json = serialize(summary);
        String role = user.getRoles().stream().map(Role::getCode).sorted().findFirst().orElse("USER");
        jdbc.update("""
            INSERT INTO audit_logs (id, actor_id, actor_role, action, resource_type, resource_id, request_id, result, summary, created_at)
            VALUES (?,?,?,?,?,?,?,?,?,NOW())
            """,
            UUID.randomUUID().toString(), user.getId(), role, action, resourceType, resourceId,
            UUID.randomUUID().toString(), result, json);
    }

    private String serialize(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) return null;
        try {
            String json = objectMapper.writeValueAsString(summary);
            return json.length() > SUMMARY_MAX_CHARS ? json.substring(0, SUMMARY_MAX_CHARS) : json;
        } catch (Exception e) {
            // 审计序列化失败不能反过来让业务失败，只记录原因
            log.warn("审计摘要序列化失败 action 已跳过摘要 detail={}", e.getMessage());
            return null;
        }
    }
}
