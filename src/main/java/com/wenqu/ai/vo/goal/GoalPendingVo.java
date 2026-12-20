package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

/** 当前目标（恢复端点用）。 */
@Schema(description = "会话当前目标（无目标时 goal 为 null）")
public record GoalPendingVo(
        @Schema(description = "目标视图（null=这条会话没有目标）") GoalVo goal) {
}
