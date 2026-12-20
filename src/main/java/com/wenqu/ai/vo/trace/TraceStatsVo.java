package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 采样池概览（看板小卡）。 */
@Schema(description = "采样池概览")
public record TraceStatsVo(
        @Schema(description = "待标注样本数") long pending,
        @Schema(description = "已标注样本数") long labeled,
        @Schema(description = "已忽略样本数") long dismissed,
        @Schema(description = "最近入池时刻（从未采样为 null）") LocalDateTime lastSampledAt,
        @Schema(description = "已参与最近一轮体检对比的样本数") long inCheckup) {
}
