package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 指标断言包：key/label 与阈值。 */
@Schema(description = "指标断言")
public record GateMetricAssert(
        @Schema(description = "指标 key") String key,
        @Schema(description = "展示名") String label,
        @Schema(description = "阈值") double threshold) {
}
