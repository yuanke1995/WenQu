package com.wenqu.ai.vo.agenteval;

import com.wenqu.ai.model.AgentEvalSuite;

import java.time.LocalDateTime;

/** 评测套件视图。 */
public record AgentEvalSuiteVo(
        String id,
        String agentId,
        String name,
        Double thresholdRate,
        Double passScore,
        Integer enabled,
        String createdBy,
        LocalDateTime createTime,
        LocalDateTime updateTime) {

    public static AgentEvalSuiteVo from(AgentEvalSuite s) {
        if (s == null) return null;
        return new AgentEvalSuiteVo(s.getId(), s.getAgentId(), s.getName(), s.getThresholdRate(),
                s.getPassScore(), s.getEnabled(), s.getCreatedBy(), s.getCreateTime(), s.getUpdateTime());
    }
}
