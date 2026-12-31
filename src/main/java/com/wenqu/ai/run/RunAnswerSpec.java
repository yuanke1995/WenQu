package com.wenqu.ai.run;

/** 答复命令包：CAS 卡片终态 + 写 answer 命令 + Run 回 QUEUED。 */
public record RunAnswerSpec(String runId, String cardId, String cardStatus, String answer,
                            String commandId, String payloadJson, String idempotencyKey, String createdBy) {
}
