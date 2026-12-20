package com.wenqu.ai.vo.workflow;

import com.wenqu.ai.model.WorkflowRun;

import java.time.LocalDateTime;

/**
 * 工作流运行记录视图（管理端运行历史/详情）。
 * <p>{@code inputs/outputs/nodeTraces/stateSnapshot} 保持入库时的 JSON 文本——前端按原口径自行解析，
 * 不在服务端二次序列化，避免双重编码改变形状。
 */
public record WorkflowRunVo(
        String id,
        String workflowId,
        String dslSnapshot,
        String triggerType,
        String triggeredBy,
        String status,
        String inputs,
        String outputs,
        String nodeTraces,
        String stateSnapshot,
        Integer version,
        String dslSource,
        String apiKeyId,
        String error,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        Long durationMs,
        String projectId) {

    /** 从运行实体映射为响应视图。 */
    public static WorkflowRunVo from(WorkflowRun run) {
        if (run == null) return null;
        return new WorkflowRunVo(
                run.getId(),
                run.getWorkflowId(),
                run.getDslSnapshot(),
                run.getTriggerType(),
                run.getTriggeredBy(),
                run.getStatus(),
                run.getInputs(),
                run.getOutputs(),
                run.getNodeTraces(),
                run.getStateSnapshot(),
                run.getVersion(),
                run.getDslSource(),
                run.getApiKeyId(),
                run.getError(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getDurationMs(),
                run.getProjectId());
    }
}
