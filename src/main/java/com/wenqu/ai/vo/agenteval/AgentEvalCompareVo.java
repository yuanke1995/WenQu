package com.wenqu.ai.vo.agenteval;

import java.util.List;

/** 两次运行对比结果。 */
public record AgentEvalCompareVo(
        AgentEvalRunVo runA,
        AgentEvalRunVo runB,
        AgentEvalCompareMetricsVo metrics,
        List<AgentEvalCompareRowVo> rows,
        AgentEvalCompareCountsVo counts,
        String conclusion) {
}
