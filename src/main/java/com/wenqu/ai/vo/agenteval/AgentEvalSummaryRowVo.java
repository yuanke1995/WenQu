package com.wenqu.ai.vo.agenteval;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 总览的智能体行。
 *
 * <p>键集合：{@code agentIcon/suite/caseCount} 即使为 null 也必须出现（原实现恒 put）；
 * {@code lastRun/deltaRate/runningRun} 只在有值时才出现（原实现按分支 put）。
 */
public record AgentEvalSummaryRowVo(
        String agentId,
        String agentName,
        String agentIcon,
        Integer isBuiltin,
        int agentVersion,
        AgentEvalGateVo gate,
        AgentEvalSuiteBriefVo suite,
        Integer caseCount,
        @JsonInclude(JsonInclude.Include.NON_NULL) AgentEvalRunBriefVo lastRun,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double deltaRate,
        @JsonInclude(JsonInclude.Include.NON_NULL) AgentEvalRunningVo runningRun) {
}
