package com.wenqu.ai.vo.eval;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 两次运行对比结果。 */
@Schema(description = "两次运行对比结果")
public record EvalCompareVo(
        @Schema(description = "基线运行摘要")
        EvalRunSummaryVo runA,
        @Schema(description = "对比运行摘要")
        EvalRunSummaryVo runB,
        @Schema(description = "逐题对比（按掉分幅度排序，最该看的在前）")
        List<EvalCompareRowVo> rows,
        @Schema(description = "改善/退化/持平计数")
        EvalCompareCountsVo counts,
        @Schema(description = "两次运行是否来自不同评估集")
        boolean setChanged,
        @Schema(description = "一句话结论（是否建议发布）")
        String conclusion) {
}
