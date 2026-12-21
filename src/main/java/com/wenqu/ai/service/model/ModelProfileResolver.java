package com.wenqu.ai.service.model;

import java.util.List;
import java.util.Map;

/**
 * 模型画像建议（按模型族推断）：登记页只让用户填业务事实（模型名/类型/窗口），
 * 窗口、最大输出、思考档位这些能从族推出来的给建议值，用户不用逐个核对。
 *
 * <p>为什么单独成一个类而不是继续散在 {@link ModelRegistryService}：这些是「按名字猜」的启发式，
 * 与模型库快照/CRUD/路由无关；集中一处才好审「猜了哪些、依据是什么」。运行时可信值仍以登记字段为准，
 * 这里只供表单预填与登记页展示，不参与请求装配。
 *
 * <p>档位集合按 {@link ModelReasoningCatalog#reasoningDialectOf} 判出的方言给——方言表是各家官方
 * 文档调研来的唯一真源，这里不再抄一份模型名匹配，避免两处说法打架。
 */
public final class ModelProfileResolver {

    /** 常见族的窗口量级（官方写「1M」）：只作预填，保存前由用户核对。 */
    private static final List<String> WINDOW_1M_TOKENS = List.of(
            "deepseek", "qwen", "glm", "gpt", "claude", "gemini", "kimi", "moonshot");
    /** 有明确「官方最大输出」登记的族；其余留空=交厂商默认。 */
    private static final Map<String, Integer> MAX_OUTPUT_HINTS = Map.of(
            "deepseek", 384_000,
            "glm", 131_072);
    private static final int WINDOW_1M = 1_000_000;

    private ModelProfileResolver() {}

    /** 上下文窗口建议（仅预填）；未命中返回 null（表单保持空白，由用户填）。 */
    public static Integer suggestedContextWindow(String modelId) {
        String m = lower(modelId);
        for (String t : WINDOW_1M_TOKENS) {
            if (m.contains(t)){
                return WINDOW_1M;
                }
        }
        return null;
    }

    /** 最大输出建议（仅预填）；命中已知族给值，其余 null=不下发 max_tokens。 */
    public static Integer suggestedMaxOutput(String modelId) {
        String m = lower(modelId);
        for (Map.Entry<String, Integer> e : MAX_OUTPUT_HINTS.entrySet()) {
            if (m.contains(e.getKey())){ return e.getValue(); }
        }
        return null;
    }

    /**
     * 思考强度档位建议：按方言给出该族官方支持的档位集合（由弱到强）。
     * 未知/无强度方言返回空列表 = 只支持思考开关，不勾任何档位。
     */
    public static List<String> suggestedReasoningLevels(String modelId) {
        return switch (ModelReasoningCatalog.reasoningDialectOf(modelId)) {
            // DeepSeek V4：官方 low/high/max（medium/xhigh 归并到 high）
            case DEEPSEEK, KIMI -> List.of("low", "high", "max");
            // OpenAI o 系 / gpt-5：官方 low/medium/high，无 xhigh/max
            case OPENAI -> List.of("low", "medium", "high");
            // Qwen3.5+：none/low/medium/high/max（xhigh 归并到 max）
            case QWEN -> List.of("low", "medium", "high", "max");
            // GLM / 豆包 Seed / MiniMax M3 / Claude：五档齐全
            case GLM, DOUBAO, MINIMAX, ANTHROPIC ->
                    List.of("low", "medium", "high", "xhigh", "max");
            default -> List.of();
        };
    }

    private static String lower(String v) {
        return v == null ? "" : v.toLowerCase();
    }
}
