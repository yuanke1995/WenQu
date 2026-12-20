package com.wenqu.ai.vo.provider;

import java.util.List;

/** 选择器用的模型行（ref = providerId/modelId，不暴露 baseUrl/apiKey）。 */
public record ProviderModelOptionVo(
        String ref,
        String modelId,
        String displayName,
        String type,
        boolean visionCapable,
        boolean toolCapable,
        List<String> reasoningLevels,
        String defaultReasoningLevel,
        String thinking,
        Integer contextWindow,
        boolean quotaBlocked,
        String quotaMessage) {
}
