package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 总览待办（低于门槛 / 未建评测集 / 有变更未评测）。 */
@Schema(description = "总览待办项")
public record AgentEvalTodoVo(
        @Schema(description = "智能体 ID")
        String agentId,
        @Schema(description = "智能体名称")
        String agentName,
        @Schema(description = "类型：below=低于门槛 none=未建评测集 changed=有变更未评测")
        String kind,
        @Schema(description = "待办文案（含具体数字，如「低于门槛 · 62% / 80%」）")
        String text) {
}
