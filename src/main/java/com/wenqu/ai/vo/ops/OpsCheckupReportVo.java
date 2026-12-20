package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 一次系统巡检的完整报告。 */
@Schema(description = "一次系统巡检的完整报告")
public record OpsCheckupReportVo(
        @Schema(description = "报告 ID")
        String id,
        @Schema(description = "整体结论：ok/warn/fail（取最差项）")
        String overall,
        @Schema(description = "巡检完成时刻")
        String at,
        @Schema(description = "触发方式：manual=手动 schedule=定时")
        String trigger,
        @Schema(description = "总耗时（毫秒）")
        Long tookMs,
        @Schema(description = "逐项巡检结果")
        List<OpsCheckupCheckVo> checks,
        @Schema(description = "必须处理项数量")
        Integer failCount,
        @Schema(description = "需留意项数量")
        Integer warnCount) {
}
