package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 检索评估总览。
 *
 * <p>两种形状：<b>无评估集</b>时原实现提前返回，只有基础计数 + 排期 + 空问题集，
 * 不带 gate/lastRunMetrics/runningRun；<b>有评估集</b>时额外带这三项（可为 null）。
 * 用密封接口 + 两个 record 逐键复刻，避免空库响应凭空多出三个键。
 */
@Schema(description = "检索评估总览（无评估集与有评估集两种形状）")
public sealed interface EvalOverviewVo permits EvalOverviewVo.Empty, EvalOverviewVo.Full {

    /** 无评估集：基础计数 + 自动体检状态 + 排期 + 空问题集。 */
    @Schema(description = "无评估集：基础计数 + 自动体检状态 + 排期 + 空问题集")
    record Empty(
            @Schema(description = "当前评估集（恒为 null）")
            EvalSetVo set,
            @Schema(description = "用例数")
            Integer caseCount,
            @Schema(description = "已确认数（无评估集为 null）")
            Integer verifiedCount,
            @Schema(description = "已确认数（无评估集为 null）")
            Integer confirmedCount,
            @Schema(description = "可运行数（无评估集为 null）")
            Integer runnableCount,
            @Schema(description = "可评测数（无评估集为 null）")
            Integer evaluableCount,
            @Schema(description = "未确认数（无评估集为 null）")
            Integer weakCount,
            @Schema(description = "有期望块数（无评估集为 null）")
            Integer withExpectedCount,
            @Schema(description = "失效期望块数（无评估集为 null）")
            Integer staleExpected,
            @Schema(description = "评估集质量分（0~100）")
            int qualityScore,
            @Schema(description = "评判模型引用（空=未配置）")
            String judgeModel,
            @Schema(description = "最近一次自动体检报告（未体检为 null）")
            Map<String, Object> lastAutoReport,
            @Schema(description = "当前参数指纹（用于判断上次体检后参数是否已变）")
            String configFingerprint,
            @Schema(description = "参数相对上次体检是否已变更")
            boolean paramsStale,
            @Schema(description = "自动体检排期设置")
            EvalScheduleVo schedule,
            @Schema(description = "最近一次运行（无则 null）")
            EvalRunSummaryVo lastRun,
            @Schema(description = "基线运行（未设为 null）")
            EvalRunSummaryVo baselineRun,
            @Schema(description = "趋势点（按时间正序）")
            List<EvalTrendPointVo> trend,
            @Schema(description = "待处理分类")
            EvalOverviewIssuesVo issues) implements EvalOverviewVo {
    }

    /** 有评估集：额外带最近运行指标、门禁与运行中进度。 */
    @Schema(description = "有评估集：额外带最近运行指标、门禁与运行中进度")
    record Full(
            @Schema(description = "当前评估集")
            EvalSetVo set,
            @Schema(description = "用例数")
            Integer caseCount,
            @Schema(description = "已确认数")
            Integer verifiedCount,
            @Schema(description = "已确认数")
            Integer confirmedCount,
            @Schema(description = "可运行数")
            Integer runnableCount,
            @Schema(description = "可评测数")
            Integer evaluableCount,
            @Schema(description = "未确认数")
            Integer weakCount,
            @Schema(description = "有期望块的用例数")
            Integer withExpectedCount,
            @Schema(description = "失效期望块数")
            Integer staleExpected,
            @Schema(description = "评估集质量分（0~100）")
            int qualityScore,
            @Schema(description = "评判模型引用")
            String judgeModel,
            @Schema(description = "最近一次自动体检报告")
            Map<String, Object> lastAutoReport,
            @Schema(description = "当前参数指纹")
            String configFingerprint,
            @Schema(description = "参数相对上次体检是否已变更")
            boolean paramsStale,
            @Schema(description = "自动体检排期设置")
            EvalScheduleVo schedule,
            @Schema(description = "最近一次运行")
            EvalRunSummaryVo lastRun,
            @Schema(description = "基线运行")
            EvalRunSummaryVo baselineRun,
            @Schema(description = "趋势点")
            List<EvalTrendPointVo> trend,
            @Schema(description = "待处理分类")
            EvalOverviewIssuesVo issues,
            @Schema(description = "最近一次运行的整体指标")
            Map<String, Object> lastRunMetrics,
            @Schema(description = "门禁结果")
            Map<String, Object> gate,
            @Schema(description = "正在跑的运行进度（无则 null）")
            Map<String, Object> runningRun) implements EvalOverviewVo {
    }
}
