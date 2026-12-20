package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;

/** 对外 API 触发返回的 run 公共视图（inputs/outputs/nodeTraces 已解析为 JSON 结构）。 */
public record WorkflowApiRunVo(
        String id,
        String workflowId,
        String status,
        String triggerType,
        Integer version,
        Object inputs,
        Object outputs,
        Object nodeTraces,
        String error,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        Long durationMs) {
}
