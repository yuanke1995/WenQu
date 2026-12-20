package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

/** 计划卡的一个版本。 */
@Schema(description = "计划卡的一个版本（正文 + 产出该版的用户意见）")
public record HitlPlanVersionVo(
        @Schema(description = "该版计划正文") String plan,
        @Schema(description = "产出该版的用户修改意见（第一版为空串）") String feedback) {
}
