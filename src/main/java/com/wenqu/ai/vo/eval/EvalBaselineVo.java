package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 设为基线结果。 */
@Schema(description = "设为基线结果")
public record EvalBaselineVo(
        @Schema(description = "被设为基线的运行 ID")
        String baselineRunId) {
}
