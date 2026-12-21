package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 自动体检排期设置（间隔与下滑阈值）。 */
@Schema(description = "自动体检排期设置")
public record EvalScheduleVo(
        @Schema(description = "体检间隔（毫秒）")
        long intervalMs,
        @Schema(description = "判定下滑的阈值百分比（超过即标 decline）")
        double thresholdPct) {
}
