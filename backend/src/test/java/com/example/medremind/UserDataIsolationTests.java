package com.example.medremind;

import com.example.medremind.ai.AiProvider;
import com.example.medremind.ai.AiAuthorizedContextRepository;
import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.repository.ReminderRepository;
import com.example.medremind.security.JwtService;
import com.example.medremind.service.MedicationProfileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:isolation;MODE=MySQL",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class UserDataIsolationTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired MedicationProfileService profiles;
    @MockitoBean AiProvider provider;
    @MockitoBean com.example.medremind.ai.AiVisionClient vision;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean AiAuthorizedContextRepository contexts;
    @MockitoBean ReminderRepository reminders;
    User a, b;
    String pa, pb, conversation, relation;

    @BeforeEach void prepare() {
        Role role = roles.findById("USER").orElseGet(() -> roles.save(new Role("USER", "用户")));
        a = MemberFixture.adult(new User(UUID.randomUUID().toString(), "a_" + System.nanoTime(), "hash", "A"));
        b = MemberFixture.adult(new User(UUID.randomUUID().toString(), "b_" + System.nanoTime(), "hash", "B"));
        a.addRole(role); b.addRole(role); users.save(a); users.save(b);
        pa = UUID.randomUUID().toString(); pb = UUID.randomUUID().toString();
        for (var entry : Map.of(pa, a, pb, b).entrySet()) {
            jdbc.update("INSERT INTO medication_profiles (id,owner_user_id,profile_type,display_name,status,birth_date) VALUES (?,?,'SELF',?,'ACTIVE','1990-01-01')",
                entry.getKey(), entry.getValue().getId(), entry.getValue().getDisplayName());
        }
        conversation = UUID.randomUUID().toString(); relation = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_conversations (id,requester_id,profile_id,status) VALUES (?,?,?,'ACTIVE')", conversation, a.getId(), pa);
        jdbc.update("INSERT INTO ai_messages (id,conversation_id,role,content) VALUES (?,?,'USER','A_PRIVATE_CHAT')", UUID.randomUUID().toString(), conversation);
    }

    private String bearer(User user) { return "Bearer " + jwt.create(user); }
    private void grant(String code, boolean expired) {
        jdbc.update("INSERT INTO care_authorizations (id,family_relation_id,permission_code,expires_at) VALUES (?,?,?,?)",
            UUID.randomUUID().toString(), relation, code,
            expired ? java.sql.Timestamp.valueOf("2000-01-01 00:00:00") : null);
    }
    private void relate() {
        jdbc.update("INSERT INTO family_relations (id,profile_id,related_user_id,status) VALUES (?,?,?,'ACTIVE')", relation, pa, b.getId());
    }

    @Test void floatingHelpChecksTheSelectedProfileAndOnlySendsPageInstructions() throws Exception {
        String url = "/api/v1/ai/ask/page";
        String token = bearer(b);
        String question = "库存合计怎么算？";
        relate();
        grant("VIEW_PROFILE", true);
        jdbc.update("UPDATE medication_profiles SET display_name='PRIVATE_NAME',medical_history='PRIVATE_HISTORY' WHERE id IN (?,?)", pa, pb);
        when(provider.available()).thenReturn(true);
        when(provider.complete(anyString(), anyString())).thenReturn("规格乘以数量");
        for (var body : List.of(Map.of("page", "PROFILE", "question", question),
                Map.of("page", "PLAN", "question", question, "profileId", pa))) {
            mvc.perform(post(url).header("Authorization", token).contentType("application/json")
                    .content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refusalReason").value("NOT_AUTHORIZED"));
        }
        verify(provider, never()).complete(anyString(), anyString());
        grant("ADD_OTC_REMINDER", false);
        for (var body : List.of(Map.of("page", "PLAN", "question", question),
                Map.of("page", "PLAN", "question", question, "profileId", pa),
                Map.of("page", "PROFILE", "question", question, "profileId", pb))) {
            mvc.perform(post(url).header("Authorization", token).contentType("application/json")
                    .content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("规格乘以数量"))
                .andExpect(jsonPath("$.conversationId").doesNotExist());
        }
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(provider, org.mockito.Mockito.times(3)).complete(anyString(), prompts.capture());
        assertThat(prompts.getAllValues()).allSatisfy(p -> assertThat(p).contains(question).doesNotContain(pa, pb, "PRIVATE_"));
        assertThat(prompts.getAllValues().get(0)).contains("计划录入助手", "规格乘以");
        assertThat(prompts.getAllValues().get(2)).contains("用药档案详情");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_conversations WHERE requester_id=?", Integer.class, b.getId())).isZero();
    }

    @Test void floatingHelpAcrossBusinessPagesUsesOnlyWhitelistedGuides() throws Exception {
        String url = "/api/v1/ai/ask/page";
        String token = bearer(b);
        String question = "这个页面怎么操作？";
        relate();
        grant("VIEW_REMINDERS", false);
        when(provider.available()).thenReturn(true);
        when(provider.complete(anyString(), anyString())).thenReturn("操作说明");
        for (var page : com.example.medremind.dto.AiDtos.HelpPage.values()) {
            String id = page.name().equals("PLAN_LIST") ? pa : pb;
            mvc.perform(post(url).header("Authorization", token).contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("page", page, "question", question, "profileId", id))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("操作说明"));
        }
        jdbc.update("UPDATE care_authorizations SET revoked_at=NOW() WHERE family_relation_id=?", relation);
        mvc.perform(post(url).header("Authorization", token).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("page", "PLAN_LIST", "question", question, "profileId", pa))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.refusalReason").value("NOT_AUTHORIZED"));
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(provider, org.mockito.Mockito.times(com.example.medremind.dto.AiDtos.HelpPage.values().length))
            .complete(anyString(), prompts.capture());
        assertThat(prompts.getAllValues()).allSatisfy(p -> assertThat(p).contains("页面：", question)
            .doesNotContain(pa, pb, "A_PRIVATE_CHAT"));
    }

    @Test void floatingHistoryChecksAccountAndProfileBeforeLimitAndAgainOnOpen() throws Exception {
        relate(); grant("VIEW_PROFILE", false); grant("VIEW_REMINDERS", false);
        String url = "/api/v1/ai/conversations", token = bearer(b);
        String shared = UUID.randomUUID().toString();
        String insert = "INSERT INTO ai_conversations (id,requester_id,profile_id,status) VALUES (?,?,?,'ACTIVE')";
        jdbc.update(insert, shared, b.getId(), pa);
        for (int i = 0; i < 21; i++) jdbc.update(insert, UUID.randomUUID().toString(), b.getId(), pb);
        jdbc.update("UPDATE ai_conversations SET pinned_at=NOW() WHERE profile_id=?", pb);
        mvc.perform(get(url).param("profileId", pa).header("Authorization", token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(shared));
        mvc.perform(get(url + "/" + shared).param("profileId", pa).header("Authorization", token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.profileId").value(pa));
        mvc.perform(get(url + "/" + conversation).param("profileId", pa).header("Authorization", token))
            .andExpect(status().isNotFound());
        mvc.perform(get(url + "/" + shared).param("profileId", pb).header("Authorization", token))
            .andExpect(status().isNotFound());
        jdbc.update("UPDATE care_authorizations SET revoked_at=NOW() WHERE family_relation_id=?", relation);
        mvc.perform(get(url+"/"+shared).header("Authorization",token)).andExpect(status().isForbidden());
        for (var path : java.util.List.of(url, url + "/" + shared)) {
            mvc.perform(get(path).param("profileId", pa).header("Authorization", token))
                .andExpect(status().isForbidden());
        }
    }

    @Test void remindersOnlyCannotReadStatisticsCsvOrMedicineDetails() throws Exception {
        relate();
        grant("VIEW_REMINDERS",false);
        for (String path : java.util.List.of("/statistics","/statistics/export","/medication-profiles/"+pa+"/medicines")) {
            mvc.perform(get("/api/v1"+path).param("profileId",pa).header("Authorization",bearer(b)))
                .andExpect(status().isNotFound());
        }
    }

    @Test void conversationsArePrivateEvenWhenProfileIsShared() throws Exception {
        relate(); grant("VIEW_PROFILE", false); grant("VIEW_REMINDERS", false);
        mvc.perform(get("/api/v1/ai/conversations").header("Authorization", bearer(b)))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get("/api/v1/ai/conversations/" + conversation).header("Authorization", bearer(b)))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/ai/conversations/" + conversation).header("Authorization", bearer(a)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.messages[0].content").value("A_PRIVATE_CHAT"));
        for (User caller : new User[]{a, b}) {
            mvc.perform(post("/api/v1/ai/ask").header("Authorization", bearer(caller))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                    "question", "今天需要吃什么药", "profileId", pb, "conversationId", conversation))))
                .andExpect(status().isConflict());
        }
        mvc.perform(post("/api/v1/ai/suggestions/foreign-message/apply").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isNotFound());
        verifyNoInteractions(provider);
    }

    @Test void otherAccountsCannotReadProfilesRemindersRecordsOrCalendar() throws Exception {
        assertThat(profiles.list(b)).extracting(p -> p.id()).containsExactly(pb);
        for (String path : new String[]{"/api/v1/reminders?profileId=" + pa,
            "/api/v1/medication-records?profileId=" + pa,
            "/api/v1/reminders/calendar?profileId=" + pa + "&month=2026-10"}) {
            mvc.perform(get(path).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        }
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        mvc.perform(post("/api/v1/ai/ask").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                "question", "PRIVATE_QUESTION_WITHOUT_ACCESS", "profileId", pa))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.refusalReason").value("NOT_AUTHORIZED"));
        assertThat(jdbc.queryForList("SELECT summary FROM audit_logs WHERE actor_id=?", String.class, b.getId()))
            .allMatch(summary -> !summary.contains("PRIVATE_QUESTION_WITHOUT_ACCESS"));
        verify(provider, never()).complete(anyString(), anyString());
    }

    @Test void familyRelationshipDoesNotGrantImplicitOrExpiredPermissions() {
        relate();
        assertThat(profiles.list(b)).extracting(p -> p.id()).doesNotContain(pa);
        grant("VIEW_PROFILE", false);
        assertThat(profiles.hasPermission(b, pa, "VIEW_PROFILE")).isTrue();
        assertThat(profiles.hasPermission(b, pa, "VIEW_REMINDERS")).isFalse();
        assertThat(profiles.hasPermission(b, pa, "CONFIRM_MEDICATION")).isFalse();
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        grant("VIEW_REMINDERS", true);
        assertThat(profiles.hasPermission(b, pa, "VIEW_REMINDERS")).isFalse();
        assertThat(contexts.load(b.getId(), pa).reason()).isEqualTo("NOT_AUTHORIZED");
        jdbc.update("UPDATE care_authorizations SET revoked_at=CURRENT_TIMESTAMP WHERE family_relation_id=?", relation);
        assertThat(profiles.list(b)).extracting(p -> p.id()).doesNotContain(pa);
    }

    @Test void adminRoleDoesNotExposeAllMedicalProfiles() {
        Role admin = roles.findById("ADMIN").orElseGet(() -> roles.save(new Role("ADMIN", "管理员")));
        b.addRole(admin); users.save(b);
        assertThat(profiles.list(b)).extracting(p -> p.id()).containsExactly(pb);
    }

    @Test void readOnlyFamilyCannotRecordMedicationOrEditOthersPlans() throws Exception {
        relate(); grant("VIEW_PROFILE", false); grant("VIEW_REMINDERS", false);
        var task = mock(ReminderRepository.TaskRow.class);
        when(task.profileId()).thenReturn(pa);
        when(reminders.findTaskById("private-task")).thenReturn(task);
        mvc.perform(post("/api/v1/reminders/private-task/actions").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"TAKEN\"}"))
            .andExpect(status().isNotFound());
        when(reminders.findPlan("private-plan")).thenReturn(new ReminderRepository.PlanRef(
            "private-plan", pa, "medicine", "药品", "SELF_OTC", null, a.getId(), null));
        mvc.perform(delete("/api/v1/reminders/plans/private-plan").header("Authorization", bearer(b)))
            .andExpect(status().isNotFound());
        verify(reminders, never()).softDeletePlan(anyString());
        assertThat(profiles.list(b).stream().filter(p -> p.id().equals(pa)).findFirst().orElseThrow().birthDate()).isNotNull();
        jdbc.update("DELETE FROM care_authorizations WHERE family_relation_id=? AND permission_code='VIEW_PROFILE'", relation);
        assertThat(profiles.list(b).stream().filter(p -> p.id().equals(pa)).findFirst().orElseThrow().birthDate()).isNull();
    }

    @Test void avatarsArePrivateAndCannotBeClaimedByAnotherAccount() throws Exception {
        String path = "/api/v1/avatars/00000000-0000-0000-0000-000000000001.png";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/me/profile").header("Authorization", bearer(b))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                "username", b.getUsername(), "displayName", "B", "avatar", path))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_AVATAR"));
    }

    @Test void floatingPhotoUsesTheSelectedImageAndKeepsMainChatSeparate() throws Exception {
        String image = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_images(id,owner_id,image_data,image_mime,byte_size) VALUES(?,?,?,'image/png',3)",
            image, a.getId(), new byte[]{1,2,3});
        // H2 不支持已有计划查询的 MySQL JSON 函数。仅本人获准的资料明细用固定数据；
        // 页面授权、其他档案拒绝和图片归属仍由真实服务检查。
        org.mockito.Mockito.doReturn(new AiAuthorizedContextRepository.AuthorizedContext(
            new AiAuthorizedContextRepository.ProfileView(pa,"A","SELF"),"本人资料",List.of(),null))
            .when(contexts).load(org.mockito.ArgumentMatchers.eq(a.getId()),org.mockito.ArgumentMatchers.eq(pa),org.mockito.ArgumentMatchers.anyString());
        when(vision.available()).thenReturn(true);
        when(vision.complete(anyString(),anyString(),org.mockito.ArgumentMatchers.any(),anyString())).thenReturn("已读取图片");
        for (String path : List.of("/ai/ask/page/stream", "/ai/ask/stream")) {
            for (String scenario : List.of("photo", "other", "unauthorized")) {
                boolean other = scenario.equals("other");
                String id = scenario.equals("photo") ? pa : pb;
                var body = Map.of("page","PLAN","profileId",id,"imageId",image,"question","","conversationId",conversation);
                String result = mvc.perform(post("/api/v1"+path).header("Authorization",bearer(other?b:a))
                    .contentType("application/json").accept("text/event-stream").content(json.writeValueAsBytes(body)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                if (scenario.equals("photo")) {
                    // 档案咨询流现在与浮窗共用历史会话；页面问答流仍不落库。
                    var assertions = assertThat(result).contains("event: delta","已读取图片","event: done");
                    if (path.endsWith("/ask/stream")) assertions.contains(conversation);
                    else assertions.doesNotContain(conversation);
                } else {
                    assertThat(result).contains("event: error").doesNotContain("已读取图片","event: done");
                }
            }
        }
        verify(vision,org.mockito.Mockito.times(2)).complete(anyString(),anyString(),org.mockito.ArgumentMatchers.any(),anyString());
        // 只有档案咨询流（photo 场景）把图片提问写入历史，页面问答流不写。
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE image_id=?", Integer.class, image)).isEqualTo(1);
        verify(provider, never()).complete(anyString(),anyString());
        verify(provider, never()).stream(anyString(),anyString(),org.mockito.ArgumentMatchers.any());
    }

    @Test void floatingStreamUsesOnlyAuthorizedPageAndNeverEndsAnInterruptedReply() throws Exception {
        String url="/api/v1/ai/ask/page/stream";
        when(provider.available()).thenReturn(true);
        when(provider.stream(anyString(),anyString(),org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            java.util.function.Consumer<String> emit = inv.getArgument(2);
            String prompt = inv.getArgument(1);
            assertThat(prompt).contains("计划录入助手").doesNotContain(pa,pb,"PRIVATE_HISTORY");
            emit.accept("先核对");
            if (prompt.contains("中断")) throw new AiProvider.Unavailable("中断");
            emit.accept("数量");
            return "先核对数量";
        });
        for (String question : List.of("怎么算？","中断测试","无权限测试")) {
            String id=question.contains("无权限")?pa:pb;
            var response=mvc.perform(post(url).header("Authorization",bearer(b)).contentType("application/json")
                .accept("text/event-stream").content(json.writeValueAsBytes(Map.of("page","PLAN","profileId",id,"question",question))))
                .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
            String body=response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            if (id.equals(pa)) assertThat(body).contains("NOT_AUTHORIZED").doesNotContain("event: done","event: delta");
            else if (question.contains("中断")) assertThat(body).contains("先核对","event: error").doesNotContain("event: done");
            else assertThat(body).contains("event: delta","先核对","数量","event: done");
        }
    }

    @Test void floatingConsultContinuesItsOwnConversationAndRejectsForeignConversationIds() throws Exception {
        org.mockito.Mockito.doReturn(new AiAuthorizedContextRepository.AuthorizedContext(
            new AiAuthorizedContextRepository.ProfileView(pa,"A","SELF"),"本人资料",List.of(),null))
            .when(contexts).load(org.mockito.ArgumentMatchers.eq(a.getId()),org.mockito.ArgumentMatchers.eq(pa),org.mockito.ArgumentMatchers.anyString());
        when(provider.available()).thenReturn(true);
        when(provider.stream(anyString(),anyString(),org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            java.util.function.Consumer<String> emit = inv.getArgument(2);
            emit.accept("续聊回复");
            return "续聊回复";
        });
        String url = "/api/v1/ai/ask/stream";
        String own = mvc.perform(post(url).header("Authorization",bearer(a)).contentType("application/json")
            .accept("text/event-stream")
            .content(json.writeValueAsBytes(Map.of("question","接着问","profileId",pa,"conversationId",conversation))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(own).contains("event: delta","续聊回复","event: done",conversation);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE conversation_id=? AND role='ASSISTANT'",
            Integer.class, conversation)).isEqualTo(1);

        String foreign = mvc.perform(post(url).header("Authorization",bearer(b)).contentType("application/json")
            .accept("text/event-stream")
            .content(json.writeValueAsBytes(Map.of("question","接着问","profileId",pb,"conversationId",conversation))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(foreign).contains("event: error","CONVERSATION_NOT_FOUND").doesNotContain("event: done","续聊回复");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE conversation_id=? AND role='ASSISTANT'",
            Integer.class, conversation)).isEqualTo(1);

        String fresh = mvc.perform(post(url).header("Authorization",bearer(a)).contentType("application/json")
            .accept("text/event-stream")
            .content(json.writeValueAsBytes(Map.of("question","新会话","profileId",pa))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(fresh).contains("event: done").doesNotContain(conversation);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_MP3",matches="true")
    void floatingSpeechUrlRequiresTheSameUserAndCanOnlyBeDownloadedOnce() throws Exception {
        String root="/api/v1/ai/reply-speech/mp3";
        String data=json.writeValueAsString(Map.of("text","你好，测试语音播放。"));
        var result=mvc.perform(post(root).header("Authorization",bearer(a)).contentType("application/json")
            .content(data)).andExpect(status().isOk()).andReturn();
        String url="/api/v1"+json.readTree(result.getResponse().getContentAsByteArray()).get("url").asText();
        mvc.perform(get(url).header("Authorization",bearer(b))).andExpect(status().isGone());
        var mp3=mvc.perform(get(url).header("Authorization",bearer(a))).andExpect(status().isOk())
            .andExpect(content().contentType("audio/mpeg")).andReturn().getResponse().getContentAsByteArray();
        assertThat(mp3.length).isGreaterThan(1000);
        mvc.perform(get(url).header("Authorization",bearer(a))).andExpect(status().isGone());
    }
}
