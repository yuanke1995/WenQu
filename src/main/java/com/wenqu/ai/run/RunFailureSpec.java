package com.wenqu.ai.run;

/** RUNNING 失败收敛参数包。 */
public record RunFailureSpec(String runId, long fencingToken, String errorCode, String errorMessage,
                             String eventType, String payloadJson) {
}
