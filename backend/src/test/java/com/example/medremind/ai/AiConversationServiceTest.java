package com.example.medremind.ai;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.dto.AiDtos;
import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "对话归属"的回归测试。
 *
 * 锁住的是一条很容易被顺手改回去的规则：客户端带着一个查不到的对话 id 提问时，
 * 后端**不能**默默另开一段对话——前端会把响应里的新 id 记下来继续用，
 * 于是用户后续的提问全部落进一段他从未创建过的对话里，表现就是"话题自己切换了"，
 * 而且界面上没有任何线索解释发生了什么。正确做法是明确报错，把"要不要新建"交回用户。
 *
 * 这条路径排在一次成功的模型调用之后，手工验证需要一个可用的模型服务才能走到，
 * 所以用纯 Mockito 的单元测试把行为固定下来。
 */
class AiConversationServiceTest {

    /** 不能命中安全边界，否则会提前返回拒答，走不到对话归属那一步 */
    private static final String QUESTION = "今天我需要吃哪些药？";

    private static User testUser() {
        User user = new User("u-1", "tester", "hash", "测试用户");
        // 审计里会取角色码；不设置的话取不到，会退化成 USER，但显式给上更贴近真实
        user.addRole(new Role("USER", "普通用户"));
        return user;
    }

    /**
     * 准备好一条"能走到对话归属"的调用链：模型可用、授权资料非空、且带上一个测试用户。
     *
     * JdbcTemplate 刻意不 stub 任何方法：Mockito 对 List 返回类型默认给空列表，
     * 正好就是"这个对话 id 在库里查不到"的情形，也正是这条规则要处理的输入。
     */
    private static AiConversationService service(JdbcTemplate jdbc) {
        AiProvider provider = mock(AiProvider.class);
        when(provider.code()).thenReturn("EXTERNAL_API");
        when(provider.available()).thenReturn(true);
        when(provider.complete(anyString(), anyString())).thenReturn("按已审核医嘱，今天需要服用…");

        AiAuthorizedContextRepository contexts = mock(AiAuthorizedContextRepository.class);
        when(contexts.load(anyString(), any(), anyString())).thenReturn(new AiAuthorizedContextRepository.AuthorizedContext(
            new AiAuthorizedContextRepository.ProfileView("p-1", "测试档案", "SELF"),
            "已审核医嘱摘要", List.of(), "OK"));

        return new AiConversationService(jdbc, provider, visionClient(), contexts, new ObjectMapper());
    }

    /** 视觉客户端按"已配置"打桩：这些用例不带图，可用性只是让带图分支不被提前拦下 */
    private static AiVisionClient visionClient() {
        AiVisionClient vision = mock(AiVisionClient.class);
        when(vision.available()).thenReturn(true);
        return vision;
    }

    @Test
    void historicalQuestionsUseHistoricalEvidenceAndReturnCitations() {
        User user=testUser();JdbcTemplate jdbc=mock(JdbcTemplate.class);AiProvider provider=mock(AiProvider.class);
        when(provider.available()).thenReturn(true);when(provider.code()).thenReturn("TEST");when(provider.complete(anyString(),anyString())).thenReturn("历史计划已停止，来源为人工核对资料。");
        AiAuthorizedContextRepository contexts=mock(AiAuthorizedContextRepository.class);
        var citation=new AiAuthorizedContextRepository.Citation("SYSTEM_NOTICE","历史用药计划 · 测试药","已停止","提供人","","原始资料与已登记记录","plan-1");
        when(contexts.loadHistorical(eq(user),eq("p-1"),anyString())).thenReturn(new AiAuthorizedContextRepository.AuthorizedContext(new AiAuthorizedContextRepository.ProfileView("p-1","测试档案","SELF"),"历史计划已停止；原始资料与已登记记录",List.of(citation),null));
        var response=new AiConversationService(jdbc,provider,visionClient(),contexts,new ObjectMapper()).ask(user,new AiDtos.AskRequest("过往用药计划有哪些？","p-1",null,null));
        assertThat(response.citations()).hasSize(1);assertThat(response.answer()).contains("已停止");
        verify(provider).complete(contains("不得当作当前有效计划"),contains("原始资料与已登记记录"));
        org.mockito.Mockito.verify(contexts,org.mockito.Mockito.never()).load(anyString(),any(),anyString());
    }
    @Test
    void noHistoricalEvidenceDoesNotCallTheModelOrFallBackToCurrentPlans() {
        User user=testUser();AiProvider provider=mock(AiProvider.class);AiAuthorizedContextRepository contexts=mock(AiAuthorizedContextRepository.class);
        when(contexts.loadHistorical(eq(user),eq("p-1"),anyString())).thenReturn(new AiAuthorizedContextRepository.AuthorizedContext(new AiAuthorizedContextRepository.ProfileView("p-1","测试档案","SELF"),"",List.of(),"NO_HISTORY"));
        var response=new AiConversationService(mock(JdbcTemplate.class),provider,visionClient(),contexts,new ObjectMapper()).ask(user,new AiDtos.AskRequest("过往用药计划有哪些？","p-1",null,null));
        assertThat(response.answer()).contains("未找到匹配");org.mockito.Mockito.verify(provider,org.mockito.Mockito.never()).complete(anyString(),anyString());org.mockito.Mockito.verify(contexts,org.mockito.Mockito.never()).load(anyString(),any(),anyString());
    }
    /** 带来的 id 查不到：必须明确拒绝，而不是悄悄另开一段 */
    @Test
    void rejectsUnknownConversationInsteadOfSilentlyStartingANewOne() {
        BusinessException error = assertThrows(BusinessException.class,
            () -> service(mock(JdbcTemplate.class))
                .ask(testUser(), new AiDtos.AskRequest(QUESTION, null, "conv-does-not-exist", null)));

        assertThat(error.getCode()).isEqualTo("CONVERSATION_NOT_FOUND");
        // 必须是 409 而不是 404：前端把 404/405/501 当作"接口尚未实现"并据此降级为演示数据
        // （见 frontend/src/api/request.js），用 404 会被误报成"该功能尚未实现"
        assertThat(error.getStatus().value()).isEqualTo(409);
    }

    /** 没带 id（会话的第一句、或用户刚点了"新建对话"）：照常新建，这条路径不能一起被禁掉 */
    @Test
    void startsANewConversationWhenNoIdIsProvided() {
        AiDtos.AskResponse response = service(mock(JdbcTemplate.class))
            .ask(testUser(), new AiDtos.AskRequest(QUESTION, null, null, null));

        assertThat(response.conversationId()).isNotBlank();
    }

    /**
     * 批量删除只动本人名下的对话。
     *
     * 请求里混进别人的 id 时不能整批失败，也不能把别人的对话删掉——
     * 前者会让用户反复重试，后者是越权删除。这里用数据库返回的归属过滤结果来固定行为。
     */
    @Test
    void deletesOnlyConversationsOwnedByTheRequester() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("SELECT id FROM ai_conversations"), eq(String.class), any(Object[].class)))
            .thenReturn(List.of("conv-mine"));
        when(jdbc.queryForList(contains("SELECT c.source_id"), eq(String.class), any(Object[].class)))
            .thenReturn(List.of("source-1"));

        AiDtos.DeleteConversationsResponse response = service(jdbc).deleteConversations(testUser(),
            new AiDtos.DeleteConversationsRequest(List.of("conv-mine", "conv-someone-else")));

        assertThat(response.deleted()).isEqualTo(1);
        assertThat(response.deletedIds()).containsExactly("conv-mine");
        // 外键顺序：引用 → 消息 → 对话
        verify(jdbc).update(contains("DELETE FROM ai_citations"), any(Object[].class));
        verify(jdbc).update(contains("DELETE FROM ai_messages"), any(Object[].class));
        verify(jdbc).update(contains("DELETE FROM ai_conversations"), any(Object[].class));
    }
}
