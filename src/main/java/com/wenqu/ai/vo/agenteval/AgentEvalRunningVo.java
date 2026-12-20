package com.wenqu.ai.vo.agenteval;

/** 运行中进度（id/done/total）。 */
public record AgentEvalRunningVo(String id, long done, Integer total) {
}
