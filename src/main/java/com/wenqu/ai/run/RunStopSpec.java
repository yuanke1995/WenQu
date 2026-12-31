package com.wenqu.ai.run;

/** 停止命令包。 */
public record RunStopSpec(String runId, String eventType, String payloadJson) {
}
