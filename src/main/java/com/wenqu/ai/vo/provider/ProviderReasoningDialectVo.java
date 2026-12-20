package com.wenqu.ai.vo.provider;

import java.util.Map;

/** 思考参数方言目录条目（档位→effort 收敛表与内置思考预算）。 */
public record ProviderReasoningDialectVo(
        String value,
        String label,
        Map<String, String> effort,
        Map<String, Integer> budget) {
}
