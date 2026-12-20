package com.wenqu.ai.vo.agenteval;

/** 对比计数。 */
public record AgentEvalCompareCountsVo(int changed, int worse, int better, int onlyBFailed) {
}
