package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对比指标（全部可空：评判不可用/失败运行没有对应值）。 */
@Schema(description = "对比指标（全部可空：评判不可用/失败运行没有对应值）")
public record AgentEvalCompareMetricsVo(
        @Schema(description = "A 运行通过率")
        Double passRateA,
        @Schema(description = "B 运行通过率")
        Double passRateB,
        @Schema(description = "A 运行平均分")
        Double avgScoreA,
        @Schema(description = "B 运行平均分")
        Double avgScoreB,
        @Schema(description = "A 运行单题平均耗时（毫秒）")
        Long avgLatencyA,
        @Schema(description = "B 运行单题平均耗时（毫秒）")
        Long avgLatencyB,
        @Schema(description = "A 运行单题平均 tokens")
        Double avgTokensA,
        @Schema(description = "B 运行单题平均 tokens")
        Double avgTokensB) {
}
