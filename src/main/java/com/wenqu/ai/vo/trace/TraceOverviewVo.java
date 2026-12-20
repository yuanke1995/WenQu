package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 追踪运营概览（看板顶栏）。
 * <p>{@code trend} 的逐日结构由聚合 SQL 决定，保持动态行。
 */
@Schema(description = "追踪运营概览")
public record TraceOverviewVo(
        @Schema(description = "统计天数（1/7/30/90）") int days,
        @Schema(description = "对话型记录数") long chat,
        @Schema(description = "工作流运行数") long workflow,
        @Schema(description = "合计") long total,
        @Schema(description = "工作流成功率（百分比；无运行记 100）") double successRate,
        @Schema(description = "对话耗时的 P95（毫秒）") long p95Ms,
        @Schema(description = "无引用率（百分比）") double noCitationRate,
        @Schema(description = "无命中率（百分比）") double noHitRate,
        @Schema(description = "逐日趋势") List<Map<String, Object>> trend) {
}
