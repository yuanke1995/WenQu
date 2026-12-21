package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 供应商卡片上的模型速览（最多 12 条，超出折叠为「+N」）。 */
@Schema(description = "供应商卡片上的模型速览")
public record ProviderModelBriefVo(
        @Schema(description = "模型 ID")
        String modelId,
        @Schema(description = "显示名")
        String displayName,
        @Schema(description = "模型类型")
        String modelType,
        @Schema(description = "登记的上下文窗口")
        Integer contextWindow) {
}
