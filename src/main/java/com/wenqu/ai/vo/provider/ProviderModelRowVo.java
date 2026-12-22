package com.wenqu.ai.vo.provider;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 供应商管理页「管理模型」的登记行（含三态原值与解析结果，供编辑回显）。 */
@Schema(description = "供应商管理页「管理模型」的登记行")
public record ProviderModelRowVo(
        @Schema(description = "登记行 ID")
        String id,
        @Schema(description = "模型 ID")
        String modelId,
        @Schema(description = "显示名")
        String displayName,
        @Schema(description = "模型类型：chat/vision/embedding/rerank/audio/omni/ocr/other")
        String modelType,
        @Schema(description = "图片理解三态原值：1=支持 0=不支持 null=自动判定")
        Integer visionCapable,
        @Schema(description = "工具调用三态原值：1=支持 0=不支持 null=自动判定")
        Integer toolCapable,
        @Schema(description = "思考能力：auto/none/switchable/always")
        String thinking,
        @Schema(description = "图片能力的解析结果（auto 已按类型/模型名判定）")
        boolean visionResolved,
        @Schema(description = "工具调用能力的解析结果")
        boolean toolCapableResolved,
        @Schema(description = "思考能力登记原值（编辑回填用，避免 auto 被解析结果写死）")
        String thinkingRaw,
        @Schema(description = "支持的思考强度档位")
        List<String> reasoningLevels,
        @Schema(description = "默认思考强度")
        String defaultReasoningLevel,
        @Schema(description = "思考参数映射覆盖项（dialect/effort/budget；未覆盖为 null）")
        Object reasoningParams,
        @Schema(description = "不点名方言时按模型名判定的结果")
        String reasoningDialectAuto,
        @Schema(description = "登记的上下文窗口")
        Integer contextWindow,
        @Schema(description = "登记的最大输出 tokens")
        Integer maxOutput,
        @Schema(description = "是否启用")
        boolean enabled) {
}
