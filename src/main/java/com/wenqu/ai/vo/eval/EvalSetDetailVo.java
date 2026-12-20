package com.wenqu.ai.vo.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 评估集详情（质量统计 + 可选用例行）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalSetDetailVo(
        EvalSetVo set,
        List<EvalCaseRowVo> cases,
        int caseCount,
        int verifiedCount,
        int confirmedCount,
        int runnableCount,
        int evaluableCount,
        int reviewCount,
        int weakCount,
        int withExpectedCount,
        int staleExpected,
        int qualityScore) {
}
