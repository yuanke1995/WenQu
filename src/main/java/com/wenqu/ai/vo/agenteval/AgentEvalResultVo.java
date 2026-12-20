package com.wenqu.ai.vo.agenteval;

import com.wenqu.ai.model.AgentEvalResult;

import java.time.LocalDateTime;

/** 逐条评测结果视图（answer/sources/toolCalls 保持原 JSON 文本）。 */
public record AgentEvalResultVo(
        String id,
        String runId,
        String caseId,
        String question,
        String answer,
        String sources,
        String toolCalls,
        Double recall,
        Double faithfulness,
        Double relevance,
        String judgeNote,
        String judgeMode,
        Double score,
        Integer passed,
        String failureReason,
        Long latencyMs,
        Long tokens,
        LocalDateTime createTime) {

    public static AgentEvalResultVo from(AgentEvalResult r) {
        if (r == null) return null;
        return new AgentEvalResultVo(r.getId(), r.getRunId(), r.getCaseId(), r.getQuestion(), r.getAnswer(),
                r.getSources(), r.getToolCalls(), r.getRecall(), r.getFaithfulness(), r.getRelevance(),
                r.getJudgeNote(), r.getJudgeMode(), r.getScore(), r.getPassed(), r.getFailureReason(),
                r.getLatencyMs(), r.getTokens(), r.getCreateTime());
    }
}
