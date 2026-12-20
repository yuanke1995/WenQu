package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 待批计划卡列表包络。 */
@Schema(description = "待批计划卡列表（每条会话最多一张）")
public record HitlPlanCardsVo(
        @Schema(description = "待批计划卡") List<HitlPlanCardVo> items) {
}
