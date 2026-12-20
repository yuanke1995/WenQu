package com.wenqu.ai.vo.eval;

/** 自动体检排期设置（间隔与下滑阈值）。 */
public record EvalScheduleVo(long intervalMs, double thresholdPct) {
}
