package com.wenqu.ai.vo.agent;

/** 回滚结果：应用的历史版本号 + 回滚后的智能体视图。 */
public record AgentRollbackVo(String id, int appliedVersion, AgentVo agent) {
}
