package com.wenqu.ai.vo.eval;

import com.wenqu.ai.model.RetrievalEvalSet;

import java.time.LocalDateTime;

/** 评估集视图（列表 / 当前集 / 详情内嵌共用）。 */
public record EvalSetVo(
        String id,
        String name,
        Integer version,
        String scopeKbId,
        LocalDateTime generatedAt,
        String source,
        Integer staleExpected,
        String baselineRunId,
        String note,
        String createdBy,
        LocalDateTime createTime,
        LocalDateTime updateTime) {

    /** 从实体映射。 */
    public static EvalSetVo from(RetrievalEvalSet s) {
        if (s == null) return null;
        return new EvalSetVo(
                s.getId(),
                s.getName(),
                s.getVersion(),
                s.getScopeKbId(),
                s.getGeneratedAt(),
                s.getSource(),
                s.getStaleExpected(),
                s.getBaselineRunId(),
                s.getNote(),
                s.getCreatedBy(),
                s.getCreateTime(),
                s.getUpdateTime());
    }
}
