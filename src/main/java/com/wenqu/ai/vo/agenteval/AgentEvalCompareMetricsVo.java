package com.wenqu.ai.vo.agenteval;

/** 对比指标（全部可空：评判不可用/失败运行没有对应值）。 */
public record AgentEvalCompareMetricsVo(
        Double passRateA,
        Double passRateB,
        Double avgScoreA,
        Double avgScoreB,
        Long avgLatencyA,
        Long avgLatencyB,
        Double avgTokensA,
        Double avgTokensB) {
}
