package com.wenqu.ai.dto;
import lombok.Data;
/** 智能体评测启动回归请求。 */
@Data
public class AgentEvalRunRequest {
    private Object caseIds;
    private Object trigger;
    private Object allowSideEffects;
    private Object revision;
}
