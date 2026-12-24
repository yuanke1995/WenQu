package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;
import com.wenqu.ai.model.WorkflowRun;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 工作流运行记录视图（管理端运行历史/详情）。
 * <p>{@code inputs/outputs/nodeTraces/stateSnapshot} 保持入库时的 JSON 文本——前端按原口径自行解析，
 * 不在服务端二次序列化，避免双重编码改变形状。
 */
@Schema(description = "工作流运行记录视图（管理端运行历史/详情）")
public record WorkflowRunVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "工作流 ID")
        String workflowId,
        @Schema(description = "本次运行锁定的 DSL 快照（执行不可变，改画布不影响历史回放）")
        String dslSnapshot,
        @Schema(description = "触发方式：manual=调试 api=外部 Key agent=智能体绑定 schedule=定时 webhook=入站回调 event=事件")
        String triggerType,
        @Schema(description = "触发者 uid")
        String triggeredBy,
        @Schema(description = "运行状态：queued/running/success/failed/timeout/waiting_approval")
        String status,
        @Schema(description = "开始节点入参（JSON 文本，前端自行解析）")
        String inputs,
        @Schema(description = "结束节点出参（JSON 文本；未结束为 null）")
        String outputs,
        @Schema(description = "节点级 trace（JSON 数组文本：节点 id/类型/状态/输入输出摘要/耗时）")
        String nodeTraces,
        @Schema(description = "挂起或失败时的执行快照（已完成节点全量输出；无快照为 null）")
        String stateSnapshot,
        @Schema(description = "本次运行基于的发布版本号（null=草稿调试运行）")
        Integer version,
        @Schema(description = "DSL 来源：draft=草稿 published=已发布版本")
        String dslSource,
        @Schema(description = "API 触发所用的 Key ID（人工/智能体触发为 null）")
        String apiKeyId,
        @Schema(description = "失败原因（成功为 null）")
        String error,
        @Schema(description = "开始时刻")
        LocalDateTime startedAt,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "总耗时（毫秒）")
        Long durationMs,
        @Schema(description = "归属工作区 ID（未挂工作区为 null）")
        String workspaceId) {

    /** 从运行实体映射为响应视图。 */
    public static WorkflowRunVo from(WorkflowRun run) {
        if (run == null){ return null; }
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
                run.getWorkspaceId());
    }
}
