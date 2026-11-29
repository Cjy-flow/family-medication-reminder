package com.example.medremind;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 溯源问答图片输入的边界测试。
 *
 * 验的是三条硬边界：
 * 1. 图片只属于上传者本人——别人的 id 读不到（也不区分"没有"与"无权"，防试探）；
 * 2. 带图提问在视觉模型未配置时明确拒答，绝不拿文本模型硬答图片；
 * 3. 没有文字也没有图片的提问被入口拦住。
 *
 * "未配置"分支必须显式固定下来：后端启动时也会读项目根目录的 .env.launcher，
 * 开发机上通常配了 AI_API_KEY 与视觉模型，若沿用真实配置，这条测试会去调用外部接口、
 * 也测不到"未配置"这条路径。这里把三个相关属性清空，测试结果与本机配置无关。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:aiimages;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "app.ai.provider=none",
    "app.ai.vision-model=",
    "app.ai.external.api-key="
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AiImageInputTests {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private String ownerToken;
    private String strangerToken;

    /** 只有 PNG 文件头的假图片：上传校验只看文件头，视觉模型未配置时字节不会真的发出去 */
    private static byte[] fakePng() {
        byte[] header = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        byte[] body = new byte[256];
        byte[] all = new byte[header.length + body.length];
        System.arraycopy(header, 0, all, 0, header.length);
        System.arraycopy(body, 0, all, header.length, body.length);
        return all;
    }

    @BeforeEach
    void prepareAccounts() throws Exception {
        ownerToken = register("imgowner");
        strangerToken = register("imgother");
    }

    private String register(String prefix) throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        String response = mvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                    "username", prefix + "_" + suffix,
                    "password", "passw0rd123",
                    "displayName", "图片测试用户"))))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("accessToken").asText();
    }

    private byte[] pngBytes() {
        return fakePng();
    }

    @Test
    void uploadThenAskWithoutVisionFallsBackToRefusal() throws Exception {
        String uploaded = mvc.perform(multipart("/api/v1/ai/images")
                .file(new MockMultipartFile("file", "药盒.png", "image/png", pngBytes()))
                .header("Authorization", "Bearer " + ownerToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").isNotEmpty())
            .andReturn().getResponse().getContentAsString();
        String imageId = json.readTree(uploaded).get("id").asText();

        // 本人可读回：字节与类型一致
        byte[] stored = pngBytes();
        mvc.perform(get("/api/v1/ai/images/" + imageId).header("Authorization", "Bearer " + ownerToken))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.IMAGE_PNG))
            .andExpect(result -> assertArrayEquals(stored, result.getResponse().getContentAsByteArray()));

        // 陌生人的 id 读不到：与"不存在"同一个错误，防止拿 id 试探别人的上传
        mvc.perform(get("/api/v1/ai/images/" + imageId).header("Authorization", "Bearer " + strangerToken))
            .andExpect(status().isGone());

        // 视觉模型未配置（测试环境无 AI_API_KEY）：带图提问明确拒答，不落到文本模型
        mvc.perform(post("/api/v1/ai/ask")
                .header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("question", "看看这个药盒上写了什么", "imageId", imageId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.refusal").value(true))
            .andExpect(jsonPath("$.refusalReason").value("IMAGE_NOT_CONFIGURED"));

        // 不存在的图片 id：同样是 410，而不是会被前端当作"接口未实现"的 404
        mvc.perform(post("/api/v1/ai/ask")
                .header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("question", "看看这张图", "imageId", UUID.randomUUID().toString()))))
            .andExpect(status().isGone());
    }

    @Test
    void emptyQuestionWithoutImageIsRejected() throws Exception {
        mvc.perform(post("/api/v1/ai/ask")
                .header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("question", " "))))
            .andExpect(status().isBadRequest());
    }

    @Test
    void oversizeImageIsRejected() throws Exception {
        mvc.perform(multipart("/api/v1/ai/images")
                .file(new MockMultipartFile("file", "big.png", "image/png", fakePng()) {
                    @Override public long getSize() { return 7 * 1024 * 1024; }
                })
                .header("Authorization", "Bearer " + ownerToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("IMAGE_TOO_LARGE"));
    }
}
