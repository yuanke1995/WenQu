package com.wenqu.ai.vo.agenteval;

import com.wenqu.ai.model.AgentEvalRun;

import java.time.LocalDateTime;

/** 评测运行视图（全字段，与实体序列化一致）。 */
public record AgentEvalRunVo(
        String id,
        String suiteId,
        String agentId,
        Integer agentVersion,
        Integer agentRevision,
        String overrideFingerprint,
        String triggerKind,
        String status,
        Integer total,
        Integer passed,
        Double passRate,
        Double avgScore,
        Long avgLatencyMs,
        Long totalTokens,
        String baselineRunId,
        String judgeModel,
        String answerModel,
        Double thresholdRate,
        Double passScore,
        String error,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        String createdBy,
        LocalDateTime createTime) {

    public static AgentEvalRunVo from(AgentEvalRun r) {
        if (r == null) return null;
        return new AgentEvalRunVo(r.getId(), r.getSuiteId(), r.getAgentId(), r.getAgentVersion(),
                r.getAgentRevision(), r.getOverrideFingerprint(), r.getTriggerKind(), r.getStatus(),
                r.getTotal(), r.getPassed(), r.getPassRate(), r.getAvgScore(), r.getAvgLatencyMs(),
                r.getTotalTokens(), r.getBaselineRunId(), r.getJudgeModel(), r.getAnswerModel(),
                r.getThresholdRate(), r.getPassScore(), r.getError(), r.getStartedAt(), r.getFinishedAt(),
                r.getCreatedBy(), r.getCreateTime());
    }
}
