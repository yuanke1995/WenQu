package com.wenqu.ai.vo.eval;

/** 对比的改善/退化/持平计数。 */
public record EvalCompareCountsVo(int better, int worse, int flat) {
}
