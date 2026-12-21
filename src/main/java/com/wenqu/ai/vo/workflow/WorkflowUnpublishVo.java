package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 下线结果。 */
@Schema(description = "下线结果")
public record WorkflowUnpublishVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "下线后的状态（draft）")
        String status) {
}
