package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 一轮的过程事件组。 */
@Schema(description = "一轮的过程事件组（组内按发生顺序）")
public record HitlEventTurnVo(
        @Schema(description = "轮次 ID") String turnId,
        @Schema(description = "本轮首条事件时刻（毫秒时间戳）") long startedAt,
        @Schema(description = "本轮末条事件时刻（毫秒时间戳）") long endedAt,
        @Schema(description = "本轮事件条数") int count,
        @Schema(description = "事件列表") List<HitlEventItemVo> events) {
}
