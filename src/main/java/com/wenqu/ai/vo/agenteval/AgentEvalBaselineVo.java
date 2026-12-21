package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 设基线结果。 */
@Schema(description = "设基线结果")
public record AgentEvalBaselineVo(
        @Schema(description = "被设为基线的运行 ID")
        String baselineRunId,
        @Schema(description = "实际写入基线指针的运行 ID（最近一次成功运行）")
        String appliedToRunId) {
}
