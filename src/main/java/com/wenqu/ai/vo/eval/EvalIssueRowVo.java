package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 总览待处理题（落空/低相关）。 */
@Schema(description = "总览待处理题（落空/低相关）")
public record EvalIssueRowVo(
        @Schema(description = "用例 ID")
        String caseId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "最近一次运行的 recall@5")
        double recall5,
        @Schema(description = "首个命中排名（0=未命中）")
        Integer firstRank,
        @Schema(description = "期望块数量")
        Integer expectedCount) {
}
