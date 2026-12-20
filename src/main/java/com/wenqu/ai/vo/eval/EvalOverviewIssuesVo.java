package com.wenqu.ai.vo.eval;

import java.util.List;

/** 总览待处理分类。 */
public record EvalOverviewIssuesVo(
        List<EvalIssueRowVo> miss,
        List<EvalIssueRowVo> low,
        List<EvalCaseRowVo> stale,
        int unverifiedCount) {
}
