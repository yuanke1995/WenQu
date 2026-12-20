package com.wenqu.ai.vo.eval;

import java.util.List;
import java.util.Map;

/**
 * 检索评估总览。
 *
 * <p>两种形状：<b>无评估集</b>时原实现提前返回，只有基础计数 + 排期 + 空问题集，
 * 不带 gate/lastRunMetrics/runningRun；<b>有评估集</b>时额外带这三项（可为 null）。
 * 用密封接口 + 两个 record 逐键复刻，避免空库响应凭空多出三个键。
 */
public sealed interface EvalOverviewVo permits EvalOverviewVo.Empty, EvalOverviewVo.Full {

    /** 无评估集：基础计数 + 自动体检状态 + 排期 + 空问题集。 */
    record Empty(
            EvalSetVo set,
            Integer caseCount,
            Integer verifiedCount,
            Integer confirmedCount,
            Integer runnableCount,
            Integer evaluableCount,
            Integer weakCount,
            Integer withExpectedCount,
            Integer staleExpected,
            int qualityScore,
            String judgeModel,
            Map<String, Object> lastAutoReport,
            String configFingerprint,
            boolean paramsStale,
            EvalScheduleVo schedule,
            EvalRunSummaryVo lastRun,
            EvalRunSummaryVo baselineRun,
            List<EvalTrendPointVo> trend,
            EvalOverviewIssuesVo issues) implements EvalOverviewVo {
    }

    /** 有评估集：额外带最近运行指标、门禁与运行中进度。 */
    record Full(
            EvalSetVo set,
            Integer caseCount,
            Integer verifiedCount,
            Integer confirmedCount,
            Integer runnableCount,
            Integer evaluableCount,
            Integer weakCount,
            Integer withExpectedCount,
            Integer staleExpected,
            int qualityScore,
            String judgeModel,
            Map<String, Object> lastAutoReport,
            String configFingerprint,
            boolean paramsStale,
            EvalScheduleVo schedule,
            EvalRunSummaryVo lastRun,
            EvalRunSummaryVo baselineRun,
            List<EvalTrendPointVo> trend,
            EvalOverviewIssuesVo issues,
            Map<String, Object> lastRunMetrics,
            Map<String, Object> gate,
            Map<String, Object> runningRun) implements EvalOverviewVo {
    }
}
