package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 模型矩阵的逐家对比行。 */
@Schema(description = "模型矩阵的逐家对比行")
public record ProviderMatrixEntryVo(
        @Schema(description = "供应商 ID")
        String providerId,
        @Schema(description = "供应商名称")
        String providerName,
        @Schema(description = "模型引用 providerId/modelId")
        String ref,
        @Schema(description = "模型类型：chat/vision/embedding/rerank/audio/omni/ocr/other")
        String modelType,
        @Schema(description = "显示名（未登记为 null）")
        String displayName,
        @Schema(description = "登记的上下文窗口（未登记为 null）")
        Integer contextWindow,
        @Schema(description = "该模型是否启用")
        boolean modelEnabled,
        @Schema(description = "该供应商是否启用")
        boolean providerEnabled,
        @Schema(description = "该供应商是否额度不足")
        boolean quotaBlocked,
        @Schema(description = "最近核验结果：ok/unreachable/rejected/expired（null=从未核验）")
        String verifyStatus,
        @Schema(description = "核验往返耗时（毫秒；未核验为 null）")
        Integer lastVerifyMs,
        @Schema(description = "近 7 天调用次数")
        long calls7d) {
}
