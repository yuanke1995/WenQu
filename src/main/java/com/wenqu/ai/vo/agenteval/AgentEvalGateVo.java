package com.wenqu.ai.vo.agenteval;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * 门禁状态（五态 + 上下文；gateCheck 时追加 changes）。
 *
 * <p>键集合随状态变化（原实现按分支逐项 put）：除 {@code thresholdRate} 外一律
 * {@code NON_NULL}——该键即使为 null 也必须出现（未建套件时前端据它判断「有没有门槛」）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentEvalGateVo(
        boolean hasSuite,
        @JsonInclude(JsonInclude.Include.ALWAYS) Double thresholdRate,
        int agentVersion,
        String gate,
        Integer caseCount,
        AgentEvalRunBriefVo lastRun,
        AgentEvalRunningVo runningRun,
        Boolean severe,
        List<Map<String, Object>> changes) {
}
