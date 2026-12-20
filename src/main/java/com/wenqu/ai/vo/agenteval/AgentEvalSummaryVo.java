package com.wenqu.ai.vo.agenteval;

import java.util.List;
import java.util.Map;

/** 智能体评测总览。 */
public record AgentEvalSummaryVo(
        List<AgentEvalSummaryRowVo> agents,
        Map<String, Integer> distribution,
        int suiteCount,
        int agentCount,
        int belowCount,
        Double avgPassRate,
        Double avgPassRateDelta,
        long weekRuns,
        List<AgentEvalTrendPointVo> trend,
        List<AgentEvalRecentRunVo> recentRuns,
        List<AgentEvalTodoVo> todos) {
}
