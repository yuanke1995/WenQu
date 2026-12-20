package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

/** 目标预算用量（轮次是唯一硬预算，其余为用量展示）。 */
@Schema(description = "目标预算用量")
public record GoalBudgetVo(
        @Schema(description = "已用 tokens") long tokens,
        @Schema(description = "已用时长（毫秒）") long ms,
        @Schema(description = "已用工具调用次数") int toolCalls,
        @Schema(description = "已跑轮次") int rounds,
        @Schema(description = "轮次上限（固定 20）") int maxRounds,
        @Schema(description = "轮次使用比例 0~1") double percent) {
}
