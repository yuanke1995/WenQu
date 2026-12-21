package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** Webhook 入站触发结果（异步执行，立即返回）。 */
@Schema(description = "Webhook 入站触发结果（异步执行，立即返回）")
public record WorkflowWebhookVo(
        @Schema(description = "新建的运行 ID（用于轮询结果）")
        String runId,
        @Schema(description = "运行状态（通常为 queued）")
        String status) {
}
