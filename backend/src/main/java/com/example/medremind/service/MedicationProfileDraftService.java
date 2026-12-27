package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.ProfileDtos.DraftForm;
import com.example.medremind.dto.ProfileDtos.DraftResponse;
import com.example.medremind.dto.ProfileDtos.DraftSummary;
import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class MedicationProfileDraftService {
    private static final Map<String, Integer> FORM_LIMITS = Map.ofEntries(
        Map.entry("profileType", 16), Map.entry("personName", 50), Map.entry("birthYear", 4),
        Map.entry("birthMonth", 2), Map.entry("birthDay", 2), Map.entry("gender", 16),
        Map.entry("heightCm", 140), Map.entry("weightKg", 140), Map.entry("dependentRelation", 32),
        Map.entry("medicalHistory", 2000), Map.entry("allergyHistory", 1000),
        Map.entry("emergencyContactName", 100), Map.entry("emergencyContactPhoneMasked", 32),
        Map.entry("creationReason", 300));

    private final JdbcTemplate jdbc;
    private final CryptoService crypto;
    private final ObjectMapper json;

    public MedicationProfileDraftService(JdbcTemplate jdbc, CryptoService crypto, ObjectMapper json) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.json = json;
    }

    public List<DraftSummary> list(User user) {
        return jdbc.query("""
            SELECT id, form_cipher FROM medication_profile_drafts
             WHERE user_id = ? ORDER BY updated_at DESC, id
            """, (rs, index) -> {
            DraftForm data = decode(rs.getString(2));
            String raw = data.form().get("personName");
            String name = raw == null ? "" : raw.strip();
            return new DraftSummary(rs.getString(1), name.isEmpty() ? "未命名草稿" : name + "的用药档案");
        }, user.getId());
    }

    public DraftResponse get(User user, String id) {
        return jdbc.query("""
            SELECT form_cipher FROM medication_profile_drafts WHERE id = ? AND user_id = ?
            """, (rs, index) -> new DraftResponse(id, decode(rs.getString(1))), id, user.getId())
            .stream().findFirst().orElseThrow(MedicationProfileDraftService::notFound);
    }

    public DraftResponse save(User user, String id, DraftForm data) {
        if (data.form() == null || data.form().entrySet().stream().anyMatch(field ->
            !FORM_LIMITS.containsKey(field.getKey()) || field.getValue() == null
                || field.getValue().length() > FORM_LIMITS.get(field.getKey()))) {
            throw new BusinessException("INVALID_PROFILE_DRAFT", "草稿字段不正确", HttpStatus.BAD_REQUEST);
        }
        String cipher;
        try {
            cipher = crypto.encrypt(json.writeValueAsString(data));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存档案草稿", e);
        }
        if (id == null) {
            id = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO medication_profile_drafts (id, user_id, form_cipher) VALUES (?, ?, ?)",
                id, user.getId(), cipher);
        } else {
            int updated = jdbc.update("""
                UPDATE medication_profile_drafts SET form_cipher = ?, updated_at = CURRENT_TIMESTAMP
                 WHERE id = ? AND user_id = ?
                """, cipher, id, user.getId());
            if (updated == 0) throw notFound();
        }
        return new DraftResponse(id, data);
    }

    void lockForPromotion(User user, String id) {
        List<String> rows = jdbc.queryForList("""
            SELECT id FROM medication_profile_drafts WHERE id = ? AND user_id = ? FOR UPDATE
            """, String.class, id, user.getId());
        if (rows.isEmpty()) throw notFound();
    }

    void removePromoted(User user, String id) {
        jdbc.update("DELETE FROM medication_profile_drafts WHERE id = ? AND user_id = ?", id, user.getId());
    }

    private DraftForm decode(String cipher) {
        try {
            return json.readValue(crypto.decrypt(cipher), DraftForm.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取档案草稿", e);
        }
    }

    private static BusinessException notFound() {
        return new BusinessException("PROFILE_DRAFT_NOT_FOUND", "草稿不存在或已转为正式档案", HttpStatus.NOT_FOUND);
    }
}
