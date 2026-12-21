package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

/** 巡检趋势按天聚合点。 */
@Schema(description = "巡检趋势按天聚合点")
public record OpsCheckupTrendPointVo(
        @Schema(description = "日期（yyyy-MM-dd）")
        String date,
        @Schema(description = "当天巡检次数")
        int runs,
        @Schema(description = "当天结论为 fail 的次数")
        long fail,
        @Schema(description = "当天结论为 warn 的次数")
        long warn,
        @Schema(description = "当天最差结论：ok/warn/fail")
        String overall,
        @Schema(description = "当天平均耗时（毫秒）")
        long avgTookMs) {
}
