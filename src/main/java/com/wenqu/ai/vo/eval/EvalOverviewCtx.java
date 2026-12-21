package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 总览视图组装参数：评估集/详情/判定模型/自动报告/指纹与档位/调度/运行摘要/趋势/待处理/指标/门禁/在跑。 */
@Schema(description = "评估总览组装参数")
public record EvalOverviewCtx(
        @Schema(description = "评估集") EvalSetVo set,
        @Schema(description = "评估集详情") EvalSetDetailVo detail,
        @Schema(description = "判定模型") String judgeModel,
        @Schema(description = "自动报告") Map<String, Object> lastAutoReport,
        @Schema(description = "配置指纹") String configFingerprint,
        @Schema(description = "参数是否过期") boolean paramsStale,
        @Schema(description = "调度信息") EvalScheduleVo schedule,
        @Schema(description = "最近运行摘要") EvalRunSummaryVo lastRun,
        @Schema(description = "基线运行摘要") EvalRunSummaryVo baselineRun,
        @Schema(description = "趋势点") List<EvalTrendPointVo> trend,
        @Schema(description = "待处理分类") EvalOverviewIssuesVo issues,
        @Schema(description = "最近运行指标") Map<String, Object> lastRunMetrics,
        @Schema(description = "门禁结果") Map<String, Object> gate,
        @Schema(description = "在跑进度") Map<String, Object> runningRun) {

    /** 无评估集时的精简形状（gate/lastRunMetrics/runningRun 无意义）。 */
    public EvalOverviewCtx(EvalSetDetailVo detail, String judgeModel, Map<String, Object> lastAutoReport,
                           String configFingerprint, boolean paramsStale, EvalScheduleVo schedule) {
        this(null, detail, judgeModel, lastAutoReport, configFingerprint, paramsStale, schedule,
                null, null, List.of(), new EvalOverviewIssuesVo(List.of(), List.of(), List.of(), 0),
                Map.of(), null, null);
    }
}
