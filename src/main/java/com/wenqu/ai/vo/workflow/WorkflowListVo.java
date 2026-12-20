package com.wenqu.ai.vo.workflow;

import java.util.List;

/** 工作流列表视图（按「我创建的 / 共享给我的」分栏）。 */
public record WorkflowListVo(List<WorkflowVo> mine) {
}
