package com.wenqu.ai.vo.agenteval;

/** 总览待办（低于门槛 / 未建评测集 / 有变更未评测）。 */
public record AgentEvalTodoVo(String agentId, String agentName, String kind, String text) {
}
