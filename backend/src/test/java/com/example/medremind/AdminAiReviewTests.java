package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AdminDtos;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 问答审核：分页筛选、标记复核、删除时按 引用→消息→图片→对话→来源 的顺序清理。
 *
 * 数据直接入库而不是走 /ai/ask：审核侧不关心模型是否可用，只关心既有对话能否被正确管理。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:adminaireview",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminAiReviewTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;

    User admin;

    @BeforeEach void setup() {
        for (String code : new String[]{"USER", "ADMIN"}) {
            if (!roles.existsById(code)) roles.save(new Role(code, code));
        }
        User u = new User(UUID.randomUUID().toString(), "review_" + UUID.randomUUID().toString().replace("-", ""),
            encoder.encode("ExistingSecret123"), "审核管理员");
        u.addRole(roles.findById("ADMIN").orElseThrow());
        admin = users.saveAndFlush(u);
    }

    String auth() { return "Bearer " + jwt.create(admin); }

    record Seed(String conversationId, String sourceId, String imageId) { }

    /** 造一段带消息、图片与引用的对话。 */
    Seed seedConversation() {
        String conversationId = UUID.randomUUID().toString();
        String profileId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO ai_conversations (id, requester_id, profile_id, status, provider, created_at, title)
            VALUES (?,?,?,?,?,NOW(),?)
            """, conversationId, admin.getId(), profileId, "ACTIVE", "OLLAMA", "待复核问答");

        String userMessageId = UUID.randomUUID().toString();
        String aiMessageId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_messages (id, conversation_id, role, content, created_at) VALUES (?,?,?,?,NOW())",
            userMessageId, conversationId, "USER", "这种药能和另一种一起吃吗？");
        jdbc.update("INSERT INTO ai_messages (id, conversation_id, role, content, created_at) VALUES (?,?,?,?,NOW())",
            aiMessageId, conversationId, "ASSISTANT", "请以说明书和医嘱为准。");

        String imageId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO ai_images (id, owner_id, image_data, image_mime, byte_size, created_at)
            VALUES (?,?,?,?,?,NOW())
            """, imageId, admin.getId(), new byte[]{1, 2, 3, 4}, "image/png", 4);
        jdbc.update("UPDATE ai_messages SET image_id = ? WHERE id = ?", imageId, userMessageId);

        String sourceId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_sources (id, source_type, source_title, source_version) VALUES (?,?,?,?)",
            sourceId, "LEAFLET", "演示说明书", "v1.0");
        jdbc.update("INSERT INTO ai_citations (id, ai_message_id, source_id, created_at) VALUES (?,?,?,NOW())",
            UUID.randomUUID().toString(), aiMessageId, sourceId);
        return new Seed(conversationId, sourceId, imageId);
    }

    @Test void reviewPaginateAndCascadeDeleteConversation() throws Exception {
        Seed seed = seedConversation();
        String conversationId = seed.conversationId();

        mvc.perform(get("/api/v1/admin/ai-conversations")
                .param("status", "PENDING").param("userId", admin.getId())
                .param("page", "1").param("pageSize", "10")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(10))
            .andExpect(jsonPath("$.total").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
            .andExpect(jsonPath("$.items[?(@.id == '" + conversationId + "')].reviewStatus", hasItem("PENDING")))
            .andExpect(jsonPath("$.items[?(@.id == '" + conversationId + "')].messageCount", hasItem(2)));

        mvc.perform(get("/api/v1/admin/ai-conversations/" + conversationId + "/messages")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.role == 'USER')]").exists())
            .andExpect(jsonPath("$[?(@.role == 'ASSISTANT')]").exists());

        AdminDtos.AiConversationReviewRequest review =
            new AdminDtos.AiConversationReviewRequest("FLAGGED", "需人工核对来源");
        mvc.perform(post("/api/v1/admin/ai-conversations/" + conversationId + "/review")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(review)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reviewStatus").value("FLAGGED"))
            .andExpect(jsonPath("$.reviewNote").value("需人工核对来源"))
            .andExpect(jsonPath("$.reviewedBy").value(admin.getId()));

        mvc.perform(get("/api/v1/admin/ai-conversations").param("status", "FLAGGED").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == '" + conversationId + "')]").exists());
        mvc.perform(get("/api/v1/admin/ai-conversations").param("status", "REVIEWED").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == '" + conversationId + "')]").doesNotExist());

        mvc.perform(delete("/api/v1/admin/ai-conversations/" + conversationId).header("Authorization", auth()))
            .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_conversations WHERE id = ?", Integer.class, conversationId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE conversation_id = ?", Integer.class, conversationId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_citations WHERE ai_message_id NOT IN (SELECT id FROM ai_messages)", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_sources WHERE id = ?", Integer.class, seed.sourceId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_images WHERE id = ?", Integer.class, seed.imageId())).isZero();

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM audit_logs WHERE resource_id = ? AND action IN
            ('ADMIN_AI_REVIEW','ADMIN_AI_CONVERSATION_DELETE')
            """, Integer.class, conversationId)).isEqualTo(2);
    }

    @Test void invalidReviewStatusAndFilterAreRejected() throws Exception {
        String conversationId = seedConversation().conversationId();
        mvc.perform(post("/api/v1/admin/ai-conversations/" + conversationId + "/review")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new AdminDtos.AiConversationReviewRequest("PENDING", "x"))))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/ai-conversations").param("status", "BOGUS")
                .header("Authorization", auth()))
            .andExpect(status().isBadRequest());
        // 非法请求不能改变复核状态
        assertThat(jdbc.queryForObject("SELECT review_status FROM ai_conversations WHERE id = ?", String.class, conversationId))
            .isEqualTo("PENDING");
    }
}
