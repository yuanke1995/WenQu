package com.wenqu.ai.vo.workflow;

/** Webhook 入站触发结果（异步执行，立即返回）。 */
public record WorkflowWebhookVo(String runId, String status) {
}
