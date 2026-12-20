package com.wenqu.ai.vo.qa;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 问答看板总览。
 * <p>{@code feedback/topQuestions/noHitQuestions/trend/health/prev} 的结构由聚合 SQL 与打分公式决定，
 * 保持动态结构（{@code prev} 在全时段统计时为 null）。
 */
@Schema(description = "问答看板总览")
public record QaSummaryVo(
        @Schema(description = "统计范围天数（0=全部）") int range,
        @Schema(description = "问答总数") long total,
        @Schema(description = "无命中率（百分比）") double noHitRate,
        @Schema(description = "引用率（百分比）") double citationRate,
        @Schema(description = "反馈汇总") Map<String, Object> feedback,
        @Schema(description = "高频问题") List<Map<String, Object>> topQuestions,
        @Schema(description = "无命中高频问题") List<Map<String, Object>> noHitQuestions,
        @Schema(description = "逐日趋势") List<Map<String, Object>> trend,
        @Schema(description = "健康度（命中/引用/满意/体检加权）") Map<String, Object> health,
        @Schema(description = "上一个等长窗口的对照（全时段统计为 null）") Map<String, Object> prev,
        @Schema(description = "数据截止时刻") LocalDateTime dataThrough) {
}
