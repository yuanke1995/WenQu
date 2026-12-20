package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 选择器用的模型行（ref = providerId/modelId，不暴露 baseUrl/apiKey）。 */
@Schema(description = "选择器用的模型行（不暴露 baseUrl/apiKey）")
public record ProviderModelOptionVo(
        @Schema(description = "模型引用 providerId/modelId")
        String ref,
        @Schema(description = "模型 ID")
        String modelId,
        @Schema(description = "显示名（未登记时回落 modelId）")
        String displayName,
        @Schema(description = "模型类型：chat/vision/embedding/rerank/audio/omni/ocr/other")
        String type,
        @Schema(description = "是否具备图片理解能力（已按类型与模型名判定）")
        boolean visionCapable,
        @Schema(description = "是否支持工具调用（已按类型与模型名判定）")
        boolean toolCapable,
        @Schema(description = "支持的思考强度档位（空=只支持思考开关）")
        List<String> reasoningLevels,
        @Schema(description = "默认思考强度（空=未设默认）")
        String defaultReasoningLevel,
        @Schema(description = "思考能力：auto/none/switchable/always")
        String thinking,
        @Schema(description = "登记的上下文窗口（null=未登记，用全局默认）")
        Integer contextWindow,
        @Schema(description = "是否额度不足（供应商级，选择器据此标灰禁选）")
        boolean quotaBlocked,
        @Schema(description = "额度不足原因")
        String quotaMessage) {
}
