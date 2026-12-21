package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 总览行的套件摘要（三设置字段做兜底，与改造前一致）。 */
@Schema(description = "总览行的套件摘要（三设置字段已兜底）")
public record AgentEvalSuiteBriefVo(
        @Schema(description = "套件 ID")
        String id,
        @Schema(description = "通过率门槛百分比")
        double thresholdRate,
        @Schema(description = "单条通过分门槛")
        double passScore,
        @Schema(description = "是否启用：1=是 0=否")
        int enabled) {
}
