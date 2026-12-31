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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:adminleaflets",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminLeafletTests {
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
        User u = new User(UUID.randomUUID().toString(), "notice_" + UUID.randomUUID().toString().replace("-", ""),
            encoder.encode("ExistingSecret123"), "说明书管理员");
        u.addRole(roles.findById("ADMIN").orElseThrow());
        admin = users.saveAndFlush(u);
    }

    String auth() { return "Bearer " + jwt.create(admin); }

    private String memberToken() {
        User user = new User(UUID.randomUUID().toString(), "member_" + UUID.randomUUID(),
            encoder.encode("ExistingSecret123"), "普通用户");
        user.addRole(roles.findById("USER").orElseThrow());
        return "Bearer " + jwt.create(users.saveAndFlush(user));
    }

    @Autowired com.example.medremind.ai.AiAuthorizedContextRepository context;
    @Autowired com.example.medremind.service.MedicineService catalog;
    private final String medicine = UUID.randomUUID().toString();
    private final String collection = "/api/v1/admin/medicines/" + medicine + "/leaflets";
    private static final String ITEMS = "/api/v1/admin/leaflets/";

    @BeforeEach void medicine() {
        jdbc.update("INSERT INTO medicine_categories(id,name,category_type,status) VALUES (?,'分类','OTC','ACTIVE')", medicine);
        jdbc.update("""
            INSERT INTO medicines(id,display_name,generic_name,category_id,category_version,status)
            VALUES (?,?,'药品',?,1,'PUBLISHED')
            """, medicine, medicine, medicine);
    }

    private String body(String version, String content) throws Exception {
        return json.writeValueAsString(new AdminDtos.LeafletRequest("来源", version, content,
            null, null, null, null, null, null, null, null));
    }

    private String create(String version) throws Exception {
        var response = mvc.perform(post(collection).header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(version, "正文" + version)))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))
            .andExpect(jsonPath("$.publishedAt").doesNotExist()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("id").asText();
    }

    private void change(String id, String next) throws Exception {
        var result = mvc.perform(post(ITEMS + id + "/status").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new AdminDtos.LeafletStatus(next))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(next));
        if ("PUBLISHED".equals(next)) result.andExpect(jsonPath("$.reviewedBy").value(admin.getId()))
            .andExpect(jsonPath("$.publishedAt").isNotEmpty());
    }

    private String digest() {
        StringBuilder output = new StringBuilder();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(context, "appendLeaflets",
            output, new java.util.ArrayList<>(), medicine);
        return output.toString();
    }

    @Autowired org.springframework.cache.CacheManager caches;
    @Test void catalogCacheHitAndEvictionUseSelectedProvider() throws Exception {
        String expected=System.getenv("GRAD_CACHE");
        if (expected!=null) assertThat(caches.getClass().getSimpleName()).containsIgnoringCase(expected);
        String id=create("cached");
        assertThat(catalog.list(medicine,null)).hasSize(1);
        assertThat(caches.getCache("medicineCatalog").get(medicine+"|")).isNotNull();
        jdbc.update("UPDATE medicines SET display_name='synthetic-replaced' WHERE id=?",medicine);
        assertThat(catalog.list(medicine,null)).hasSize(1);
        change(id,"PUBLISHED");
        assertThat(caches.getCache("medicineCatalog").get(medicine+"|")).isNull();
        assertThat(catalog.list(medicine,null)).isEmpty();
    }

    @Test void retiredMedicineDisappearsFromCachedSearch() throws Exception {
        assertThat(catalog.list(medicine,null)).hasSize(1);
        mvc.perform(post("/api/v1/admin/medicines/"+medicine+"/status").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new AdminDtos.MedicineStatusRequest("RETIRED"))))
            .andExpect(status().isOk());
        assertThat(catalog.list(medicine,null)).isEmpty();
    }

    @Test void redisFailureBypassesCatalogOnly() {
        var cfg = new com.example.medremind.config.CatalogCacheConfiguration();
        var fault = new org.springframework.data.redis.RedisConnectionFailureException("offline");
        cfg.errorHandler().handleCacheClearError(fault,caches.getCache("medicineCatalog"));
        assertThat(cfg.available()).isFalse();
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
            () -> cfg.errorHandler().handleCacheGetError(fault,
                new org.springframework.cache.concurrent.ConcurrentMapCache("other"), "test"));
    }

    @Test void questionFiltersBeforeLimitingAndOmitsUnrelatedSources() throws Exception {
        String id=create("target");
        change(id,"PUBLISHED");
        for(int i=0;i<9;i++){
            String other=java.util.UUID.randomUUID().toString();
            jdbc.update("INSERT INTO medicines(id,display_name,generic_name,category_id,category_version,status) VALUES (?,?,?, ?,1,'PUBLISHED')",
                other,"无关名字"+i,"无关通用名"+i,medicine);
            jdbc.update("INSERT INTO medicine_leaflets(id,medicine_id,title,content,version_label,published_at,status) VALUES (?,?,?,?,'v1',CURRENT_TIMESTAMP,'PUBLISHED')",
                java.util.UUID.randomUUID().toString(),other,"无关标题"+i,"无关正文");
        }
        var out=new StringBuilder();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(context,"appendLeaflets",out,new java.util.ArrayList<>(),medicine+" 的资料");
        assertThat(out.toString()).contains("正文target").doesNotContain("无关正文");
    }

    @Test void lifecycleEvictsCatalogAndFiltersSources() throws Exception {
        String first = create("first");
        assertThat(catalog.list(medicine, null).get(0).leaflet()).isNull();
        change(first, "PUBLISHED");
        var cached = catalog.list(medicine, null);
        assertThat(cached.get(0).leaflet().versionLabel()).isEqualTo("first");
        byte[] payload = org.springframework.util.SerializationUtils.serialize(cached);
        try (var in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(payload))) {
            assertThat(in.readObject()).isEqualTo(cached);
        }
        jdbc.update("UPDATE medicine_leaflets SET published_at='2020-01-01' WHERE id=?", first);
        String second = create("second");
        assertThat(digest()).contains("正文first").doesNotContain("正文second");
        change(second, "PUBLISHED");
        assertThat(catalog.get(medicine).leaflet().versionLabel()).isEqualTo("second");
        assertThat(digest()).contains("正文second").doesNotContain("正文first");
        mvc.perform(put(ITEMS + second).header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body("second", "修订正文")))
            .andExpect(status().isOk());
        assertThat(catalog.list(medicine, null).get(0).leaflet().content()).isEqualTo("修订正文");
        assertThat(digest()).contains("修订正文");
        change(second, "RETIRED");
        assertThat(catalog.list(medicine, null).get(0).leaflet().versionLabel()).isEqualTo("first");
        assertThat(digest()).doesNotContain("修订正文");
        mvc.perform(get(collection).header("Authorization", auth())).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2));
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE resource_id=? AND actor_id=?",
            String.class, second, admin.getId())).containsExactlyInAnyOrder("ADMIN_LEAFLET_CREATE",
                "ADMIN_LEAFLET_STATUS", "ADMIN_LEAFLET_UPDATE", "ADMIN_LEAFLET_STATUS");
        change(first, "DRAFT");
        assertThat(catalog.get(medicine).leaflet()).isNull();
    }

    @Test void validatesVersionAndText() throws Exception {
        create("v1");
        String id = create("v2");
        for (var request : java.util.List.of(post(collection), put(ITEMS + id))) {
            mvc.perform(request.header("Authorization", auth()).contentType(MediaType.APPLICATION_JSON)
                .content(body(" v1 ", "内容"))).andExpect(status().isConflict());
        }
        for (String invalid : new String[]{body(" ", "正文"), body("v3", "字".repeat(21846)), body("v3", " ")}) {
            mvc.perform(post(collection).header("Authorization", auth()).contentType(MediaType.APPLICATION_JSON)
                .content(invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/v1/admin/medicines/missing/leaflets").header("Authorization", auth()))
            .andExpect(status().isNotFound());
        mvc.perform(post(ITEMS + id + "/status").header("Authorization", auth()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"status\":\"INVALID\"}")).andExpect(status().isBadRequest());
    }

    @Test void rejectsAllMemberOperations() throws Exception {
        String token = memberToken();
        for (var request : java.util.List.of(get(collection), post(collection), put(ITEMS + "x"), post(ITEMS + "x/status"))) {
            mvc.perform(request.header("Authorization", token)).andExpect(status().isForbidden());
        }
    }
}
