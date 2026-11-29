package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.dto.MedicineDtos;
import com.example.medremind.repository.InteractionRepository;
import com.example.medremind.repository.InteractionRepository.AllergenRow;
import com.example.medremind.repository.InteractionRepository.InteractionRow;
import com.example.medremind.repository.InteractionRepository.PlanMedicine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 药物相互作用与过敏提示。
 *
 * 三条边界：
 * 1. 只在"当前在服计划"范围内做两两比对，不去猜用户可能吃什么药；
 * 2. 命中只提示、不阻断，也不调整剂量——系统不替代医生判断；
 * 3. 每条提示都带来源标题与版本，前端必须一并展示。
 */
@Service
public class InteractionService {

    public static final String DISCLAIMER =
        "以上为本地知识库摘录，仅供核对，不构成用药建议；是否合用请遵医嘱或咨询药师。";

    private final InteractionRepository interactions;
    private final MedicationProfileService profiles;

    public InteractionService(InteractionRepository interactions, MedicationProfileService profiles) {
        this.interactions = interactions;
        this.profiles = profiles;
    }

    @Transactional(readOnly = true)
    public MedicineDtos.InteractionCheckResponse check(User user, String profileId) {
        String target = (profileId == null || profileId.isBlank())
            ? profiles.resolveCurrentProfileId(user) : profileId;
        if (target == null) {
            return new MedicineDtos.InteractionCheckResponse(null, List.of(), List.of(), DISCLAIMER);
        }
        profiles.requirePermission(user, target, "VIEW_PROFILE");

        List<PlanMedicine> planMedicines = interactions.activePlanMedicines(target);
        List<String> ids = planMedicines.stream().map(PlanMedicine::medicineId).toList();
        List<InteractionRow> rows = interactions.activeForMedicines(ids);

        List<MedicineDtos.InteractionHit> hits = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < planMedicines.size(); i++) {
            for (int j = i + 1; j < planMedicines.size(); j++) {
                PlanMedicine a = planMedicines.get(i);
                PlanMedicine b = planMedicines.get(j);
                collect(rows, a, b, hits, seen);
                collect(rows, b, a, hits, seen);
            }
        }

        List<MedicineDtos.AllergyHit> allergies = allergyHits(target, planMedicines);
        return new MedicineDtos.InteractionCheckResponse(target, hits, allergies, DISCLAIMER);
    }

    /** 药品详情页：这条药在知识库里记录了哪些相互作用 */
    @Transactional(readOnly = true)
    public List<MedicineDtos.InteractionView> forMedicine(String medicineId) {
        return interactions.listByMedicine(medicineId).stream()
            .map(row -> new MedicineDtos.InteractionView(row.id(), row.interactingGeneric(),
                row.riskLevel(), riskLabel(row.riskLevel()), row.summary(), row.advice(),
                row.sourceTitle(), row.sourceVersion()))
            .toList();
    }

    /**
     * 给 AI 上下文用的紧凑摘要。
     *
     * 返回空串表示"没有命中"，调用方据此不追加段落；
     * 摘要里明确写出"资料不足不等于安全"，避免模型把"没查到"说成"可以同服"。
     */
    @Transactional(readOnly = true)
    public String digestForProfile(String profileId) {
        List<PlanMedicine> planMedicines = interactions.activePlanMedicines(profileId);
        if (planMedicines.isEmpty()) return "";
        List<String> ids = planMedicines.stream().map(PlanMedicine::medicineId).toList();
        List<InteractionRow> rows = interactions.activeForMedicines(ids);

        StringBuilder digest = new StringBuilder();
        for (int i = 0; i < planMedicines.size(); i++) {
            for (int j = i + 1; j < planMedicines.size(); j++) {
                PlanMedicine a = planMedicines.get(i);
                PlanMedicine b = planMedicines.get(j);
                appendDigest(digest, rows, a, b);
                appendDigest(digest, rows, b, a);
            }
        }

        List<MedicineDtos.AllergyHit> allergies = allergyHits(profileId, planMedicines);
        if (!allergies.isEmpty()) {
            digest.append("【过敏史冲突】");
            allergies.forEach(hit -> digest.append("档案过敏史包含「").append(hit.allergyTerm())
                .append("」，与在服药品「").append(hit.medicineName()).append("」相关；"));
            digest.append("应提示用户尽快与医生或药师核对，不要自行停药或换药。\n");
        }
        if (digest.isEmpty()) return "";
        return "【相互作用与过敏（本地知识库摘录，需与说明书核对）】\n" + digest
            + "以上仅为资料提示；未检索到相互作用不等于可以同服，资料不足时必须明确说明。\n";
    }

    private static void collect(List<InteractionRow> rows, PlanMedicine source, PlanMedicine other,
                                List<MedicineDtos.InteractionHit> hits, Set<String> seen) {
        for (InteractionRow row : rows) {
            if (!row.medicineId().equals(source.medicineId())) continue;
            if (!matches(row.interactingGeneric(), other.genericName())) continue;
            if (!seen.add(row.id() + "|" + other.medicineId())) continue;
            hits.add(new MedicineDtos.InteractionHit(source.medicineId(), source.name(),
                other.name(), row.riskLevel(), riskLabel(row.riskLevel()), row.summary(),
                row.advice(), row.sourceTitle(), row.sourceVersion()));
        }
    }

    private static void appendDigest(StringBuilder digest, List<InteractionRow> rows,
                                     PlanMedicine source, PlanMedicine other) {
        for (InteractionRow row : rows) {
            if (!row.medicineId().equals(source.medicineId())) continue;
            if (!matches(row.interactingGeneric(), other.genericName())) continue;
            digest.append("「").append(source.name()).append("」与「").append(other.name())
                .append("」：").append(riskLabel(row.riskLevel())).append("风险。")
                .append(row.summary()).append(" 建议：").append(row.advice())
                .append("（来源：").append(row.sourceTitle()).append(" ").append(row.sourceVersion()).append("）\n");
        }
    }

    private List<MedicineDtos.AllergyHit> allergyHits(String profileId, List<PlanMedicine> planMedicines) {
        String history = interactions.allergyHistory(profileId);
        if (history == null || history.isBlank() || planMedicines.isEmpty()) return List.of();
        String text = history.toLowerCase(Locale.ROOT);
        List<String> ids = planMedicines.stream().map(PlanMedicine::medicineId).toList();
        Map<String, List<String>> termsByMedicine = new LinkedHashMap<>();
        for (AllergenRow row : interactions.allergensFor(ids)) {
            termsByMedicine.computeIfAbsent(row.medicineId(), key -> new ArrayList<>()).add(row.term());
        }
        List<MedicineDtos.AllergyHit> hits = new ArrayList<>();
        for (PlanMedicine medicine : planMedicines) {
            Set<String> terms = new LinkedHashSet<>();
            terms.add(medicine.genericName());
            terms.addAll(termsByMedicine.getOrDefault(medicine.medicineId(), List.of()));
            for (String term : terms) {
                if (term == null || term.length() < 2) continue;
                if (text.contains(term.toLowerCase(Locale.ROOT))) {
                    hits.add(new MedicineDtos.AllergyHit(medicine.medicineId(), medicine.name(), term));
                }
            }
        }
        return hits;
    }

    /** 名称比对：忽略空白与大小写，允许"通用名包含于对方全名" */
    private static boolean matches(String interacting, String generic) {
        String a = normalize(interacting);
        String b = normalize(generic);
        if (a.length() < 2 || b.length() < 2) return false;
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public static String riskLabel(String level) {
        return switch (level == null ? "" : level) {
            case "HIGH" -> "高";
            case "MEDIUM" -> "中";
            case "LOW" -> "低";
            default -> "待核对";
        };
    }
}
