package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 近 6 周通过率趋势点。 */
@Schema(description = "近 6 周通过率趋势点")
public record AgentEvalTrendPointVo(
        @Schema(description = "周标签：本周/上周/N 周前")
        String label,
        @Schema(description = "该周成功运行的通过率均值（该周无运行为 null）")
        Double value) {
}
