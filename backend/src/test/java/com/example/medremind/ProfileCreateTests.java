package com.example.medremind;

import com.example.medremind.domain.Role;
import com.example.medremind.domain.User;
import com.example.medremind.repository.RoleRepository;
import com.example.medremind.repository.UserRepository;
import com.example.medremind.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 新建档案的字段契约（V39）：
 * - 档案类型只接受 SELF / DEPENDENT，MIXED 必须被拒；
 * - 性别必填且只接受 MALE / FEMALE；
 * - 身高和体重可空，填了必须为正值且最多两位小数；
 * - 家属关系仅 DEPENDENT 必填，SELF 时即使前端误传也必须落库为 NULL。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:profilecreate;MODE=MySQL",
    "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@AutoConfigureMockMvc
@Sql("/isolation-schema.sql")
class ProfileCreateTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired JwtService jwt;

    User owner;

    @BeforeEach void prepare() {
        Role role = roles.findById("USER").orElseGet(() -> roles.save(new Role("USER", "用户")));
        owner = MemberFixture.adult(new User(UUID.randomUUID().toString(), "u_" + System.nanoTime(), "hash", "本人"));
        owner.addRole(role);
        users.save(owner);
    }

    private String bearer() { return "Bearer " + jwt.create(owner); }

    private String stored(String column, String id) {
        return jdbc.queryForObject("SELECT " + column + " FROM medication_profiles WHERE id = ?",
            String.class, id);
    }

    private String lastId() {
        return jdbc.queryForObject("SELECT id FROM medication_profiles WHERE created_by = ? ORDER BY created_at DESC LIMIT 1",
            String.class, owner.getId());
    }

    @Test void selfCreatesWithGenderAndHeight() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"本人","personName":"  张三  ","profileType":"SELF","gender":"MALE","heightCm":"165.50","weightKg":"52",
                     "creationReason":"本人建档"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.profileType").value("SELF"))
            .andExpect(jsonPath("$.personName").value("张三"))
            .andExpect(jsonPath("$.gender").value("MALE"))
            .andExpect(jsonPath("$.displayName").value("张三的用药档案"))
            .andExpect(jsonPath("$.heightCm").value("165.50"))
            .andExpect(jsonPath("$.weightKg").value("52.00"));
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", bearer()))
            .andExpect(jsonPath("$[0].displayName").value("张三的用药档案"))
            .andExpect(jsonPath("$[0].weightKg").value("52.00"));
        String id = lastId();
        assertThat(stored("dependent_relation", id)).isNull();
        assertThat(stored("person_name", id)).isEqualTo("张三");
    }

    @Test void selfIgnoresMistakenRelation() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"本人","personName":"张三","profileType":"SELF","gender":"FEMALE",
                     "dependentRelation":"FATHER","creationReason":"本人建档"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.dependentRelation").value(nullValue()));
        assertThat(stored("dependent_relation", lastId())).isNull();
    }

    @Test void adultCanManageSevenYearOldWithoutCreatingAnAccount() throws Exception {
        int total=(int)users.count();
        mvc.perform(post("/api/v1/medication-profiles").header("Authorization",bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("personName","模拟儿童","profileType","DEPENDENT",
                "gender","MALE","creationReason","监护人代管模拟档案",
                "birthDate",java.time.LocalDate.now().minusYears(7).toString(),"dependentRelation","SON",
                "emergencyContactName","测试联系人","emergencyContactPhoneMasked",MemberFixture.phone()))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.profileType").value("DEPENDENT"));
        assertThat(users.count()).isEqualTo(total);
    }

    @Test void dependentCreatesWithRelation() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"父亲","personName":"王大爷","profileType":"DEPENDENT","gender":"MALE","heightCm":"172",
                     "dependentRelation":"PATERNAL_GRANDFATHER","emergencyContactName":"李四","emergencyContactPhoneMasked":"13900001234","creationReason":"为父亲建档"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.profileType").value("DEPENDENT"))
            .andExpect(jsonPath("$.dependentRelation").value("PATERNAL_GRANDFATHER"));
    }

    @Test void dependentRequiresRelation() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"母亲","personName":"李阿姨","profileType":"DEPENDENT","gender":"FEMALE",
                     "creationReason":"为母亲建档"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("DEPENDENT_RELATION_REQUIRED"));
    }

    @Test void mixedTypeRejected() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"混合","personName":"张三","profileType":"MIXED","gender":"MALE","creationReason":"测试"}
                    """))
            .andExpect(status().isBadRequest());
    }

    @Test void invalidHeightRejected() throws Exception {
        for (String bad : new String[]{"0", "-1", "100000000", "170.555", "170.500", "abc"}) {
            mvc.perform(post("/api/v1/medication-profiles")
                    .header("Authorization", bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"displayName\":\"本人\",\"personName\":\"张三\",\"profileType\":\"SELF\","
                        + "\"gender\":\"MALE\",\"heightCm\":\"" + bad + "\",\"creationReason\":\"测试\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_HEIGHT"));
        }
    }

    @Test void invalidGenderRejected() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"本人","personName":"张三","profileType":"SELF","gender":"UNKNOWN","creationReason":"测试"}
                    """))
            .andExpect(status().isBadRequest());
    }

    @Test void blankPersonNameRejected() throws Exception {
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"displayName":"本人","personName":"   ","profileType":"SELF","gender":"MALE","creationReason":"测试"}
                    """))
            .andExpect(status().isBadRequest());
    }

    @Test void secondSelfProfileRejected() throws Exception {
        String body = """
            {"displayName":"本人","personName":"张三","profileType":"SELF","gender":"MALE","creationReason":"本人建档"}
            """;
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isCreated());

        // 为家人建档时必须选被照护型；再来一份本人型会打乱当前档案与计划归属
        mvc.perform(post("/api/v1/medication-profiles")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("SELF_PROFILE_EXISTS"));
    }

    @Test void validatesRealDatesAndWeightWithoutRounding() throws Exception {
        for (String invalid : new String[]{"2025-2-29", "2024-4-31", "2020-13-1", "9999-01-01", "2025-02"}) {
            create(Map.of("birthDate", invalid)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_BIRTH_DATE"));
        }
        for (String invalid : new String[]{"0", "-4", "52.001", "52.000"}) {
            create(Map.of("weightKg", invalid)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WEIGHT"));
        }
        create(Map.of("birthDate", "2024-2-9", "heightCm", "165.5", "weightKg", "0.75"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.birthDate").value("2024-02-09"))
            .andExpect(jsonPath("$.heightCm").value("165.50")).andExpect(jsonPath("$.weightKg").value("0.75"));
    }

    @Test void draftsArePrivateAndPromoteOnlyOnceWithCompleteFields() throws Exception {
        var draftBody = Map.of("form", Map.of("profileType", "DEPENDENT", "birthYear", "2024",
            "birthMonth", "2", "medicalHistory", "长期用药记录"), "medicalTags", java.util.List.of("高血糖"),
            "allergyTags", java.util.List.of("青霉素", "其他"));
        var saved = mvc.perform(post("/api/v1/medication-profiles/drafts")
                .header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(draftBody)))
            .andExpect(status().isCreated()).andReturn();
        String draftId = json.readTree(saved.getResponse().getContentAsString()).path("id").asText();
        String path = "/api/v1/medication-profiles/drafts/" + draftId;
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", bearer()))
            .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/medication-profiles/drafts").header("Authorization", bearer()))
            .andExpect(jsonPath("$[0].displayName").value("未命名草稿"));
        mvc.perform(get(path).header("Authorization", bearer()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.form.birthMonth").value("2"))
            .andExpect(jsonPath("$.data.medicalTags[0]").value("高血糖"));
        assertThat(jdbc.queryForObject("SELECT form_cipher FROM medication_profile_drafts WHERE id=?", String.class, draftId))
            .startsWith("v1:").doesNotContain("长期用药记录");

        User other = MemberFixture.adult(new User(UUID.randomUUID().toString(), "other_" + System.nanoTime(), "hash", "他人"));
        other.addRole(roles.findById("USER").orElseThrow());
        String otherToken = "Bearer " + jwt.create(users.saveAndFlush(other));
        mvc.perform(get(path).header("Authorization", otherToken)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/medication-profiles/drafts").header("Authorization", otherToken))
            .andExpect(jsonPath("$.length()").value(0));

        Map<String, String> fields = new java.util.LinkedHashMap<>(Map.of("draftId", draftId,
            "profileType", "DEPENDENT", "dependentRelation", "FATHER", "birthDate", "2024-2-29"));
        create(fields).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMERGENCY_CONTACT_REQUIRED"));
        mvc.perform(get(path).header("Authorization", bearer())).andExpect(status().isOk());
        fields.put("emergencyContactName", "李四");
        fields.put("emergencyContactPhoneMasked", "abc");
        create(fields).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PHONE"));
        fields.put("emergencyContactPhoneMasked", "13900001234");
        fields.put("medicalHistory", "高血糖\n长期用药记录");
        fields.put("allergyHistory", "青霉素\n自定义过敏原");
        create(fields).andExpect(status().isCreated())
            .andExpect(jsonPath("$.displayName").value("张三的用药档案"))
            .andExpect(jsonPath("$.birthDate").value("2024-02-29"))
            .andExpect(jsonPath("$.medicalHistory").value("高血糖\n长期用药记录"))
            .andExpect(jsonPath("$.allergyHistory").value("青霉素\n自定义过敏原"));
        assertThat(stored("emergency_contact_phone_masked", lastId())).startsWith("v1:").doesNotContain("13900001234");
        mvc.perform(get(path).header("Authorization", bearer())).andExpect(status().isNotFound());
        create(fields).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/medication-profiles").header("Authorization", bearer()))
            .andExpect(jsonPath("$.length()").value(1));
    }

    private org.springframework.test.web.servlet.ResultActions create(Map<String, String> overrides) throws Exception {
        var payload = new java.util.LinkedHashMap<>(Map.of("personName", "张三", "profileType", "SELF",
            "gender", "MALE", "creationReason", "测试建档"));
        payload.putAll(overrides);
        return mvc.perform(post("/api/v1/medication-profiles").header("Authorization", bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }
}
