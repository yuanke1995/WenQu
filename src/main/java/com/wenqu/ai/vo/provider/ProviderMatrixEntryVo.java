package com.wenqu.ai.vo.provider;

/** 模型矩阵的逐家对比行。 */
public record ProviderMatrixEntryVo(
        String providerId,
        String providerName,
        String ref,
        String modelType,
        String displayName,
        Integer contextWindow,
        boolean modelEnabled,
        boolean providerEnabled,
        boolean quotaBlocked,
        String verifyStatus,
        Integer lastVerifyMs,
        long calls7d) {
}
