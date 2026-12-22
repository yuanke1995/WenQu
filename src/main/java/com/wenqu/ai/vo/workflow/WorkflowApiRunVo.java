package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 对外 API 触发返回的 run 公共视图（inputs/outputs/nodeTraces 已解析为 JSON 结构）。 */
@Schema(description = "对外 API 触发返回的 run 公共视图（inputs/outputs/nodeTraces 已解析为 JSON 结构）")
public record WorkflowApiRunVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "工作流 ID")
        String workflowId,
        @Schema(description = "运行状态：queued/running/success/failed/timeout/waiting_approval")
        String status,
        @Schema(description = "触发方式：api=外部 Key agent=智能体绑定 manual=画布调试 schedule=定时 webhook=入站回调 event=事件")
        String triggerType,
        @Schema(description = "本次运行用的发布版本号（null=草稿调试运行）")
        Integer version,
        @Schema(description = "开始节点入参（已解析为 JSON 结构）")
        Object inputs,
        @Schema(description = "结束节点出参（已解析为 JSON 结构；未结束为 null）")
        Object outputs,
        @Schema(description = "节点级 trace 数组（已解析；每项含节点 id/类型/状态/耗时）")
        Object nodeTraces,
        @Schema(description = "失败原因（成功为 null）")
        String error,
        @Schema(description = "开始时刻")
        LocalDateTime startedAt,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "总耗时（毫秒）")
        Long durationMs) {
}
