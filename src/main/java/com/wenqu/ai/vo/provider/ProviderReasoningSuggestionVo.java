package com.wenqu.ai.vo.provider;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 按模型名判定的思考方言与登记建议（编辑弹窗预填）。 */
@Schema(description = "按模型名判定的思考方言与登记建议")
public record ProviderReasoningSuggestionVo(
        @Schema(description = "判定的方言码")
        String value,
        @Schema(description = "方言显示名")
        String label,
        @Schema(description = "建议的思考强度档位")
        List<String> reasoningLevels,
        @Schema(description = "建议的上下文窗口（预填用，保存以登记值为准）")
        Integer contextWindow,
        @Schema(description = "建议的最大输出 tokens")
        Integer maxOutput,
        @Schema(description = "判定的思考能力")
        String thinking,
        @Schema(description = "判定的图片理解能力")
        boolean visionCapable) {
}
