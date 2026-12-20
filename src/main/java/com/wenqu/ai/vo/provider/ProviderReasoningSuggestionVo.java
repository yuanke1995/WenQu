package com.wenqu.ai.vo.provider;

import java.util.List;

/** 按模型名判定的思考方言与登记建议（编辑弹窗预填）。 */
public record ProviderReasoningSuggestionVo(
        String value,
        String label,
        List<String> reasoningLevels,
        Integer contextWindow,
        Integer maxOutput,
        String thinking,
        boolean visionCapable) {
}
