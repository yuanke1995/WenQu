package com.wenqu.ai.vo.eval;

import java.time.LocalDateTime;
import java.util.Map;

/** 标签治理扫描结果（最近一次 / 立即扫描共用）。 */
public record EvalGovernanceVo(
        String id,
        String scopeKbId,
        String status,
        int itemCount,
        int staleCount,
        int unverifiedCount,
        int falseAnswerCount,
        String createdBy,
        LocalDateTime createTime,
        Map<String, Object> report) {
}
