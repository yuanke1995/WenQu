package com.wenqu.ai.vo.agenteval;

/** 总览行的套件摘要（三设置字段做兜底，与改造前一致）。 */
public record AgentEvalSuiteBriefVo(String id, double thresholdRate, double passScore, int enabled) {
}
