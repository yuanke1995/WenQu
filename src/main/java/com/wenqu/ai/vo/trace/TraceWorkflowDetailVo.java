package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作流型追踪详情。 */
@Schema(description = "工作流型追踪详情")
public record TraceWorkflowDetailVo(
        @Schema(description = "类型（恒为 workflow）") String kind,
        @Schema(description = "运行记录实体全字段（含 node_traces）") Object run,
        @Schema(description = "工作流名（已删除时回落工作流 ID）") String workflowName) {
}
