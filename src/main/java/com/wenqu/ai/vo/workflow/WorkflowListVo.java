package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 工作流列表视图（按「我创建的 / 共享给我的」分栏）。 */
@Schema(description = "工作流列表（按「我创建的 / 共享给我的」分栏）")
public record WorkflowListVo(
        @Schema(description = "本人创建的工作流")
        List<WorkflowVo> mine) {
}
