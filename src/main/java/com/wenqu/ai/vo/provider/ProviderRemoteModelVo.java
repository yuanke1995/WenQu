package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 远程拉取的模型候选（不入库，供导入预填）。 */
@Schema(description = "远程拉取的模型候选（不入库）")
public record ProviderRemoteModelVo(
        @Schema(description = "模型 ID")
        String modelId,
        @Schema(description = "自动分类的模型类型")
        String guessedType,
        @Schema(description = "自动预填的图片理解能力")
        boolean guessVisionCapable,
        @Schema(description = "按模型族预填的上下文窗口")
        Integer contextWindow,
        @Schema(description = "按模型族预填的最大输出 tokens")
        Integer maxOutput,
        @Schema(description = "该模型是否已登记")
        boolean exists) {
}
