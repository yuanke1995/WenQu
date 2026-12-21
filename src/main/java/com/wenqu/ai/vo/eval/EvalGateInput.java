package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 门禁判定输入包：本次/基线指标与分层、样本量与库范围、门禁阈值。 */
@Schema(description = "门禁判定输入")
public record EvalGateInput(
        @Schema(description = "本次指标") Map<String, Double> current,
        @Schema(description = "基线指标") Map<String, Double> baseline,
        @Schema(description = "本次分层指标") Map<String, Object> currentLayers,
        @Schema(description = "基线分层指标") Map<String, Object> baselineLayers,
        @Schema(description = "用例数") int caseCount,
        @Schema(description = "已核验用例数") int verifiedCount,
        @Schema(description = "库范围 id") String scopeKbId,
        @Schema(description = "基线 run id") String baselineRunId,
        @Schema(description = "门禁配置") GateConfig cfg) {
}
