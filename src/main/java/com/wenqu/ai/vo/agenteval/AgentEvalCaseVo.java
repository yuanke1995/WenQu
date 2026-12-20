package com.wenqu.ai.vo.agenteval;

import com.wenqu.ai.model.AgentEvalCase;

import java.time.LocalDateTime;

/** 评测用例视图。 */
public record AgentEvalCaseVo(
        String id,
        String suiteId,
        String agentId,
        String question,
        String expectedKnowledgeIds,
        String expectedDocIds,
        String expectedTools,
        String judgeMode,
        String note,
        String tags,
        String source,
        String reviewStatus,
        String origin,
        Integer enabled,
        LocalDateTime createTime,
        LocalDateTime updateTime) {

    public static AgentEvalCaseVo from(AgentEvalCase c) {
        if (c == null) return null;
        return new AgentEvalCaseVo(c.getId(), c.getSuiteId(), c.getAgentId(), c.getQuestion(),
                c.getExpectedKnowledgeIds(), c.getExpectedDocIds(), c.getExpectedTools(), c.getJudgeMode(),
                c.getNote(), c.getTags(), c.getSource(), c.getReviewStatus(), c.getOrigin(), c.getEnabled(),
                c.getCreateTime(), c.getUpdateTime());
    }
}
