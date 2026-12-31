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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理端目录维护：药品 CRUD / 上下架、条码冲突、分类版本、相互作用来源校验。
 *
 * 走真实 HTTP 链路（JwtFilter → SecurityConfig → Controller → Service → JdbcTemplate），
 * 因为这里要验证的正是"管理端请求能否带着 ADMIN 身份走完全程"，
 * 直接调 Service 会把权限与 JSON 字段映射这两层一起漏掉。
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:admincatalog",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class AdminCatalogTests {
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
        User u = new User(UUID.randomUUID().toString(), "catalog_" + UUID.randomUUID().toString().replace("-", ""),
            encoder.encode("ExistingSecret123"), "目录管理员");
        u.addRole(roles.findById("ADMIN").orElseThrow());
        admin = users.saveAndFlush(u);
    }

    String auth() { return "Bearer " + jwt.create(admin); }
    String body(Object value) throws Exception { return json.writeValueAsString(value); }

    String createCategory(String name, int version) throws Exception {
        AdminDtos.CategoryRequest request = new AdminDtos.CategoryRequest(null, name, null, "OTC", version, "ACTIVE");
        String response = mvc.perform(post("/api/v1/admin/medicine-categories").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeVersion").value(version))
            .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    AdminDtos.MedicineAdminRequest medicineRequest(String categoryId, String barcode, String spec) {
        return new AdminDtos.MedicineAdminRequest(
            "对乙酰氨基酚", "演示·对乙酰氨基酚片", null, null, null, null, categoryId, barcode,
            spec, "B-2026-001", "成人", null, "PUBLISHED");
    }

    @Test void medicineCrudRetainsV34FieldsAndAuditsEveryWrite() throws Exception {
        String categoryId = createCategory("OTC目录-" + UUID.randomUUID(), 2);
        String barcode = "690" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String created = mvc.perform(post("/api/v1/admin/medicines").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(medicineRequest(categoryId, barcode, "0.5g×20片"))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.name").value("对乙酰氨基酚"))
            .andExpect(jsonPath("$.categoryId").value(categoryId))
            .andExpect(jsonPath("$.barcode").value(barcode))
            .andExpect(jsonPath("$.spec").value("0.5g×20片"))
            .andExpect(jsonPath("$.batchNo").value("B-2026-001"))
            .andExpect(jsonPath("$.applicablePopulation").value("成人"))
            .andExpect(jsonPath("$.status").value("PUBLISHED"))
            .andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).get("id").asText();

        // 三字段必须真的落库，而不只是回显请求体
        assertThat(jdbc.queryForObject("SELECT spec FROM medicines WHERE id = ?", String.class, id)).isEqualTo("0.5g×20片");
        assertThat(jdbc.queryForObject("SELECT batch_no FROM medicines WHERE id = ?", String.class, id)).isEqualTo("B-2026-001");
        assertThat(jdbc.queryForObject("SELECT applicable_population FROM medicines WHERE id = ?", String.class, id)).isEqualTo("成人");

        // 普通用户侧也要能看到同三字段：MedicineRow / toResponse 贯通
        mvc.perform(get("/api/v1/medicines/" + id).header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.spec").value("0.5g×20片"))
            .andExpect(jsonPath("$.batchNo").value("B-2026-001"))
            .andExpect(jsonPath("$.applicablePopulation").value("成人"));

        AdminDtos.MedicineAdminRequest edited = new AdminDtos.MedicineAdminRequest(
            "对乙酰氨基酚", "演示·对乙酰氨基酚片（修订）", null, null, null, null, categoryId, barcode,
            "0.25g×12片", "B-2026-002", "儿童", null, "PUBLISHED");
        mvc.perform(put("/api/v1/admin/medicines/" + id).header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(edited)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.spec").value("0.25g×12片"))
            .andExpect(jsonPath("$.applicablePopulation").value("儿童"));

        mvc.perform(post("/api/v1/admin/medicines/" + id + "/status").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(new AdminDtos.MedicineStatusRequest("RETIRED"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RETIRED"));

        mvc.perform(get("/api/v1/admin/medicines").param("status", "RETIRED")
                .param("keyword", "对乙酰氨基酚").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '" + id + "')]").exists());

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM audit_logs WHERE resource_id = ? AND action IN
            ('ADMIN_MEDICINE_CREATE','ADMIN_MEDICINE_UPDATE','ADMIN_MEDICINE_STATUS')
            """, Integer.class, id)).isEqualTo(3);
    }

    @Test void duplicateBarcodeReturnsConflictWithStableCode() throws Exception {
        String categoryId = createCategory("OTC目录-" + UUID.randomUUID(), 1);
        String barcode = "693" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        mvc.perform(post("/api/v1/admin/medicines").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(medicineRequest(categoryId, barcode, "1g"))))
            .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/admin/medicines").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(medicineRequest(categoryId, barcode, "2g"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("BARCODE_EXISTS"));
    }

    @Test void categoryVersionIsTrackedAndInvalidEnumsAreRejected() throws Exception {
        String name = "处方目录-" + UUID.randomUUID();
        String created = mvc.perform(post("/api/v1/admin/medicine-categories").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(new AdminDtos.CategoryRequest(null, name, null, "PRESCRIPTION", 1, "ACTIVE"))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).get("id").asText();

        mvc.perform(post("/api/v1/admin/medicine-categories").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(new AdminDtos.CategoryRequest(id, name, null, "PRESCRIPTION", 3, "ACTIVE"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeVersion").value(3));
        assertThat(jdbc.queryForObject("SELECT active_version FROM medicine_categories WHERE id = ?", Integer.class, id)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medicine_category_versions WHERE category_id = ? AND version_number = 3",
            Integer.class, id)).isEqualTo(1);

        mvc.perform(post("/api/v1/admin/medicine-categories").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(new AdminDtos.CategoryRequest(id, name, null, "PRESCRIPTION", 3, "UNKNOWN"))))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/medicines").param("status", "UNKNOWN").header("Authorization", auth()))
            .andExpect(status().isBadRequest());
    }

    @Test void interactionsRequireSourceAndSupportLifecycle() throws Exception {
        String categoryId = createCategory("OTC目录-" + UUID.randomUUID(), 1);
        String barcode = "694" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String medicine = mvc.perform(post("/api/v1/admin/medicines").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(medicineRequest(categoryId, barcode, "1g"))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String medicineId = json.readTree(medicine).get("id").asText();

        AdminDtos.InteractionRequest request = new AdminDtos.InteractionRequest(
            medicineId, "布洛芬", "HIGH", "本地用药参考", "v2.1", "ACTIVE", "同服可能增加出血风险", "避免联用");
        String created = mvc.perform(post("/api/v1/admin/medicine-interactions").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(request)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.drugA").value(medicineId))
            .andExpect(jsonPath("$.drugB").value("布洛芬"))
            .andExpect(jsonPath("$.sourceTitle").value("本地用药参考"))
            .andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).get("id").asText();

        AdminDtos.InteractionRequest noSource = new AdminDtos.InteractionRequest(
            medicineId, "阿司匹林", "HIGH", "本地用药参考", "", "ACTIVE", null, null);
        mvc.perform(post("/api/v1/admin/medicine-interactions").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(noSource)))
            .andExpect(status().isBadRequest());

        mvc.perform(put("/api/v1/admin/medicine-interactions/" + id).header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(new AdminDtos.InteractionRequest(
                    medicineId, "布洛芬缓释胶囊", "MEDIUM", "本地用药参考", "v2.2", "ACTIVE", "摘要", "建议"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.risk").value("MEDIUM"))
            .andExpect(jsonPath("$.sourceVersion").value("v2.2"));

        mvc.perform(post("/api/v1/admin/medicine-interactions/" + id + "/status").header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON).content(body(new AdminDtos.InteractionStatusRequest("INACTIVE"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("INACTIVE"));

        mvc.perform(get("/api/v1/admin/medicine-interactions").header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '" + id + "')].status", org.hamcrest.Matchers.hasItem("INACTIVE")));

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM audit_logs WHERE resource_id = ? AND action IN
            ('ADMIN_INTERACTION_CREATE','ADMIN_INTERACTION_UPDATE','ADMIN_INTERACTION_STATUS')
            """, Integer.class, id)).isEqualTo(3);
    }
}
