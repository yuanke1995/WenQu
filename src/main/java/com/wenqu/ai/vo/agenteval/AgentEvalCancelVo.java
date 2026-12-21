package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 取消运行结果。 */
@Schema(description = "取消运行结果")
public record AgentEvalCancelVo(
        @Schema(description = "是否已取消")
        boolean cancelled,
        @Schema(description = "被取消的运行 ID")
        String runId) {
}
