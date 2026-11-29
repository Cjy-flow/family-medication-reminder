package com.example.medremind.ai;

import java.util.List;

/**
 * 受控问答的安全规则：与模型无关的确定性判断。
 *
 * 说明：凡是涉及诊断、剂量调整、停药换药、处方建议的问题，
 * 一律在调用模型之前直接拒答，既省成本也避免模型越界。
 */
public final class AiSafetyRules {
    private AiSafetyRules() { }

    /**
     * 命中即拒答：都是**求调整、求建议**的说法，本身没有"查资料"的意思。
     */
    private static final List<String> REFUSAL_KEYWORDS = List.of(
        "加量", "减量", "加大", "加倍", "减半", "多吃", "少吃", "多服", "少服",
        "停药", "换药", "改药", "换一种", "开药", "替代",
        "该不该", "能不能吃", "能不能停", "能吃吗", "可以吃吗",
        "推荐", "建议", "严重吗", "怎么办", "治疗"
    );

    /**
     * 话题词：既可能出现在求建议的问法里，也可能出现在完全正当的资料查询里，
     * 所以单独列，只有句子里同时出现求调整的语气时才拒答。
     *
     * 这里刻意不把"剂量""用量""吃什么药"这类词直接当成拒答词：
     * "计划里明天吃什么药"是在查本系统自己的资料，"我该吃什么药"才是在求建议。
     * 一并拒答的结果是把授权资料里的内容也挡在门外——用户问自己的用药计划，
     * 系统回一句"超出授权范围"，既没拦住风险，也答错了问题。
     */
    private static final List<String> AMBIGUOUS_KEYWORDS = List.of(
        "剂量", "用量", "吃什么药", "吃多少", "诊断", "处方", "可以吃"
    );

    /** 求调整/求建议的语气：与话题词同现时按拒答处理 */
    private static final List<String> ADVICE_MARKERS = List.of(
        "调整", "调大", "调小", "增减", "增加", "减少", "改成", "换成",
        "要不要", "能不能", "可以吗", "行吗", "合适", "严重", "怎么治", "需要"
    );

    public static final String REFUSAL_TEXT =
        "该问题涉及诊断、用药调整或处方建议，超出本系统的授权范围。"
        + "本系统只传达已审核的医嘱与用药提醒，具体用药问题请咨询开具医嘱的医生。";

    public static final String NO_MODEL_TEXT =
        "本系统当前未配置问答模型，暂时无法回答。已记录你的提问，配置模型后可以重新提问。";

    public static final String NO_DATA_TEXT =
        "当前用药档案下没有已审核的医嘱、用药提醒或说明书资料，因此无法基于授权数据回答。"
        + "本系统不会使用模型自身的医学常识作答，请先建立医嘱或查看药品说明书。";

    public static final String PROMPT_FAILURE_TEXT =
        "系统在整理已授权资料时出现异常，请稍后重试。";

    /** 命中安全边界则拒答（不调用模型） */
    public static boolean mustRefuse(String question) {
        if (question == null || question.isBlank()) return true;
        if (REFUSAL_KEYWORDS.stream().anyMatch(question::contains)) return true;
        boolean touchesSensitiveTopic = AMBIGUOUS_KEYWORDS.stream().anyMatch(question::contains);
        return touchesSensitiveTopic && ADVICE_MARKERS.stream().anyMatch(question::contains);
    }

    /** 系统提示词：把模型限制在"转述已授权资料"这一个任务上 */
    public static String systemPrompt() {
        return """
            你是"家庭用药提醒系统"内的受控问答助手，只做一件事：把下方【授权资料】转述给用户。

            必须遵守：
            1. 只依据【授权资料】回答，不得使用你自己的医学常识补充任何内容。
            2. 资料中没有的信息，直接回答"授权资料中没有相关信息"，不要推测。
            3. 不做诊断、不判断病情、不给剂量调整建议、不推荐停药换药、不推荐购药。
               资料里写明的单次剂量与服用时间可以照实转述，但不得建议增减、停用或替换。
            4. 不输出处方，不修改任何业务数据。
            5. 问到某个日期的用药安排时，以【用药计划】的起止日期、每日时间点与单次剂量为准。
               【近 7 天用药安排】只是已生成的逐日实例：**超出这 7 天时，不要因为它里面没有，
               就回答"资料中没有该日期的安排"**，而要判断那个日期是否落在某条计划范围内；
               落在范围内就按该计划的每日时间点与剂量回答，不在任何计划范围内才回答"计划中没有该日期的安排"。
            历史计划中的已结束、已停止或已删除状态必须如实说明，不得当作当前有效计划；不得据此建议继续服药。提到服药情况时只转述已登记记录，未登记不代表未服药。
            6. 资料中出现【相互作用与过敏】段落时，必须转述其中写明的风险、建议与来源；
               **该段落没有命中时，不得据此回答"可以同服"**，只能说明"本地资料未检索到相关提示，仍需与医生或药师核对"。
               过敏史是用户自填信息，只能用于提示冲突，不能据此诊断过敏或建议停药。
            7. 回答使用简体中文，简洁分段，控制在 300 字以内。
            8. 结尾固定加一句：以上内容仅为已授权信息的转述，不构成诊断或用药建议。
            """;
    }

    public static String userPrompt(String question, String authorizedContext) {
        return "【授权资料】\n" + authorizedContext + "\n\n【用户问题】\n" + question;
    }

    /** 带图问答的系统提示词：受控规则不变，追加"只解读图片里明确写出的内容"两条 */
    public static String visionSystemPrompt() {
        return systemPrompt() + """

            用户还附带了一张图片（可能是药盒、药袋、处方、医嘱单或检查报告）：
            8. 只解读图片中明确可见的文字与信息，并把它与【授权资料】对照；图片模糊、内容与用药无关或看不清时如实说明，不要猜测。
            9. 图片内容与【授权资料】冲突时，指出冲突并提醒以系统内已审核的医嘱为准，不要替用户做判断。
            """;
    }
}
