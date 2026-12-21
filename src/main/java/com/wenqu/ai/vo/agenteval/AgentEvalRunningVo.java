package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 运行中进度（id/done/total）。 */
@Schema(description = "运行中进度")
public record AgentEvalRunningVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "已完成条数")
        long done,
        @Schema(description = "总题数")
        Integer total) {
}
