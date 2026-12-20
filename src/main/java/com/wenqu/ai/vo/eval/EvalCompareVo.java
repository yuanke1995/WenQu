package com.wenqu.ai.vo.eval;

import java.util.List;

/** 两次运行对比结果。 */
public record EvalCompareVo(
        EvalRunSummaryVo runA,
        EvalRunSummaryVo runB,
        List<EvalCompareRowVo> rows,
        EvalCompareCountsVo counts,
        boolean setChanged,
        String conclusion) {
}
