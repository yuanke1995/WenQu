package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

/** 目标过程账本的一行。 */
@Schema(description = "目标过程账本的一行（过程面板深链/断线增量用）")
public record GoalEventVo(
        @Schema(description = "事件 ID（自增即写入顺序，可作增量游标）") Long id,
        @Schema(description = "事件类型") String type,
        @Schema(description = "所属轮次 ID") String turnId,
        @Schema(description = "事件载荷（已截断的原始 JSON 文本）") String payload,
        @Schema(description = "发生时刻（ISO 字符串）") String at) {
}
