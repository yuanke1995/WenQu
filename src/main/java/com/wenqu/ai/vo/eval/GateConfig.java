package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 门禁阈值配置：最少用例数、最低已核验占比、指标回退阈值。 */
@Schema(description = "门禁阈值配置")
public record GateConfig(
        @Schema(description = "最少用例数") int minCases,
        @Schema(description = "最低已核验占比") double minVerifiedPct,
        @Schema(description = "指标回退阈值") double threshold) {
}
