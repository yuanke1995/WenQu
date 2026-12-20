package com.wenqu.ai.vo.eval;

/** 总览待处理题（落空/低相关）。 */
public record EvalIssueRowVo(
        String caseId,
        String question,
        double recall5,
        Integer firstRank,
        Integer expectedCount) {
}
