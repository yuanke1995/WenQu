package com.wenqu.ai.vo.provider;

import java.util.List;

/** 供应商管理页「管理模型」的登记行（含三态原值与解析结果，供编辑回显）。 */
public record ProviderModelRowVo(
        String id,
        String modelId,
        String displayName,
        String modelType,
        Integer visionCapable,
        Integer toolCapable,
        String thinking,
        boolean visionResolved,
        boolean toolCapableResolved,
        String thinkingRaw,
        List<String> reasoningLevels,
        String defaultReasoningLevel,
        Object reasoningParams,
        String reasoningDialectAuto,
        Integer contextWindow,
        Integer maxOutput,
        boolean enabled) {
}
