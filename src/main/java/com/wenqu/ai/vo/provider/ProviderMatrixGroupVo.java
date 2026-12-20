package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 模型矩阵分组（同一裸模型名跨供应商的同源登记）。 */
@Schema(description = "模型矩阵分组（同一裸模型名跨供应商的同源登记）")
public record ProviderMatrixGroupVo(
        @Schema(description = "裸模型名（不含 providerId 前缀）")
        String modelId,
        @Schema(description = "各供应商下的同名登记")
        List<ProviderMatrixEntryVo> entries) {
}
