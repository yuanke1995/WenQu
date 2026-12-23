package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 运行详情（终态：带 output，不再带 answer 键）。 */
public record OpenRunTerminalVo(
        String runId,
        String status,
        String sessionId,
        String agentId,
        String createdAt,
        String finishedAt,
        String errorCode,
        String errorMessage,
        Object output,
        String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean idempotent) implements OpenRunView {
}
