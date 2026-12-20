package com.wenqu.ai.vo.eval;

import com.wenqu.ai.model.RetrievalEvalRun;

import java.time.LocalDateTime;

/** 运行实体视图（详情内嵌 run 字段，与实体序列化逐键一致）。 */
public record EvalRunEntityVo(
        String id,
        String setId,
        Integer setVersion,
        String scopeKbId,
        String triggerKind,
        String status,
        Integer total,
        Integer done,
        String kList,
        String paramsId,
        String groupsJson,
        String metricsJson,
        String segmentsJson,
        Integer staleExpected,
        String timedOutGroups,
        String warning,
        String error,
        String gateStatus,
        String gateJson,
        String gateExemptBy,
        String gateExemptReason,
        LocalDateTime gateExemptAt,
        String baselineRunId,
        String judgeModel,
        Long elapsedMs,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        String createdBy,
        LocalDateTime createTime) {

    /** 从实体映射。 */
    public static EvalRunEntityVo from(RetrievalEvalRun r) {
        if (r == null) return null;
        return new EvalRunEntityVo(
                r.getId(), r.getSetId(), r.getSetVersion(), r.getScopeKbId(), r.getTriggerKind(), r.getStatus(),
                r.getTotal(), r.getDone(), r.getKList(), r.getParamsId(), r.getGroupsJson(), r.getMetricsJson(),
                r.getSegmentsJson(), r.getStaleExpected(), r.getTimedOutGroups(), r.getWarning(), r.getError(),
                r.getGateStatus(), r.getGateJson(), r.getGateExemptBy(), r.getGateExemptReason(),
                r.getGateExemptAt(), r.getBaselineRunId(), r.getJudgeModel(), r.getElapsedMs(),
                r.getStartedAt(), r.getFinishedAt(), r.getCreatedBy(), r.getCreateTime());
    }
}
