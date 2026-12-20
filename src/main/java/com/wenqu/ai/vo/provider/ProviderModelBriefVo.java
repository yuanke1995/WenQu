package com.wenqu.ai.vo.provider;

/** 供应商卡片上的模型速览（最多 12 条，超出折叠为「+N」）。 */
public record ProviderModelBriefVo(
        String modelId,
        String displayName,
        String modelType,
        Integer contextWindow) {
}
