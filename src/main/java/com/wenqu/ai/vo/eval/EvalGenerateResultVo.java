package com.wenqu.ai.vo.eval;

import java.util.List;

/** 生成评估集的结果（详情 + 本次生成统计 + 版本信息）。 */
public record EvalGenerateResultVo(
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
        int qualityScore,
        int generated,
        int sourceMessages,
        Integer version,
        Object generatedAt,
        String source) {
}
