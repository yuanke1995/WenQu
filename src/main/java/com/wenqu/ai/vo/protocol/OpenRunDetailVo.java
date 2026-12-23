package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 运行详情（非终态 / 无回放终帧时沿用 answer 字段）。 */
public record OpenRunDetailVo(
        String runId,
        String status,
        String sessionId,
        String agentId,
        String createdAt,
        String finishedAt,
        String errorCode,
        String errorMessage,
        String answer,
        String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean idempotent) implements OpenRunView {
}
