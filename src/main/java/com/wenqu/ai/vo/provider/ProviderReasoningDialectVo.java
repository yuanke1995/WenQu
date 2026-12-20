package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/** 思考参数方言目录条目（档位→effort 收敛表与内置思考预算）。 */
@Schema(description = "思考参数方言目录条目")
public record ProviderReasoningDialectVo(
        @Schema(description = "方言码：OPENAI/DEEPSEEK/GLM/DOUBAO/KIMI/MINIMAX/QWEN/ANTHROPIC/NONE")
        String value,
        @Schema(description = "方言显示名")
        String label,
        @Schema(description = "档位到内置 reasoning_effort 值的收敛表（无 effort 概念为 null）")
        Map<String, String> effort,
        @Schema(description = "档位到内置思考预算 token 的表（仅 QWEN/ANTHROPIC，其余为 null）")
        Map<String, Integer> budget) {
}
