package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.service.MedicationProfileService;
import com.example.medremind.service.PasswordResetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:avatarflow",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
class AvatarFlowTests {
    private static final Path DIRECTORY = createDirectory();
    private static Path createDirectory() {
        try { return Files.createTempDirectory("medremind-avatar-test-"); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        properties.add("app.upload.avatar-dir", DIRECTORY::toString);
    }
    @AfterAll static void clean() throws IOException {
        try (var files = Files.list(DIRECTORY)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
        }
        Files.deleteIfExists(DIRECTORY);
    }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;
    @MockitoBean MedicationProfileService profiles;
    @MockitoBean PasswordResetService resets;

    private String register(String username) throws Exception {
        if (!roles.existsById("USER")) roles.save(new Role("USER", "用户"));
        String response = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "password", "pass12345", "displayName", "头像用户"))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return "Bearer " + json.readTree(response).get("accessToken").asText();
    }
    private String upload(String token, int color) throws Exception {
        BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        var file = new MockMultipartFile("file", "avatar.png", "image/png", out.toByteArray());
        String response = mvc.perform(multipart("/api/v1/me/avatar").file(file).header("Authorization", token))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("avatar").asText();
    }

    @Test void uploadReplacePresetAndDefaultPersistWithoutOverwritingProfile() throws Exception {
        String username = "avatar_" + System.nanoTime();
        String token = register(username);
        String other = register("avatar_other_" + System.nanoTime());
        String first = upload(token, 0xFF0000);
        mvc.perform(get(first).header("Authorization", token)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(first)).andExpect(status().isUnauthorized());
        mvc.perform(get(first).header("Authorization", other)).andExpect(status().isNotFound());
        String replacement = upload(token, 0x0000FF);
        assertThat(replacement).isNotEqualTo(first);
        mvc.perform(get(replacement).header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(get(first).header("Authorization", token)).andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/me/profile").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("username", username, "displayName", "新昵称", "gender", "FEMALE"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.avatar").value(replacement));
        mvc.perform(put("/api/v1/me/avatar").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content("{\"avatar\":\"a2\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.avatar").value("a2"));
        mvc.perform(get("/api/v1/me").header("Authorization", token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.avatar").value("a2"))
            .andExpect(jsonPath("$.displayName").value("新昵称"))
            .andExpect(jsonPath("$.gender").value("FEMALE"));
        mvc.perform(put("/api/v1/me/avatar").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content("{\"avatar\":\"DEFAULT\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.avatar").isEmpty());
        mvc.perform(get("/api/v1/me").header("Authorization", token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.avatar").isEmpty());
    }

    @Test void failedUploadAndInvalidPresetKeepSavedAvatar() throws Exception {
        String token = register("avatar_fail_" + System.nanoTime());
        String saved = upload(token, 0x00FF00);
        mvc.perform(multipart("/api/v1/me/avatar").file(new MockMultipartFile("file", "bad.png", "image/png", new byte[]{1,2,3}))
            .header("Authorization", token)).andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/me/avatar").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content("{\"avatar\":\"/api/v1/avatars/other.jpg\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/me").header("Authorization", token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.avatar").value(saved));
        mvc.perform(get(saved).header("Authorization", token)).andExpect(status().isOk());
    }

    @Test void existingProfileEndpointCanImmediatelySwitchUploadedPresetAndDefaultAvatars() throws Exception {
        String username = "avatar_compat_" + System.nanoTime();
        String token = register(username);
        String uploaded = upload(token, 0xFF00FF);
        for (String avatar : new String[]{"a2", ""}) {
            mvc.perform(put("/api/v1/me/profile").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", username, "displayName", "头像用户", "gender", "FEMALE", "avatar", avatar))))
                .andExpect(status().isOk());
            var response = mvc.perform(get("/api/v1/me").header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username)).andExpect(jsonPath("$.gender").value("FEMALE"))
                .andReturn().getResponse().getContentAsString();
            assertThat(json.readTree(response).path("avatar").asText("")).isEqualTo(avatar);
        }
        mvc.perform(get(uploaded).header("Authorization", token)).andExpect(status().isNotFound());
    }
}
