package com.wenqu.ai.run;

/** 挂起 WAITING_HUMAN 时的迁移参数：等待类型/引用 + 事件载荷。 */
public record RunPendingSpec(String waitingKind, String waitingRef, String eventType, String payloadJson) {
}
