package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 目标视图（右栏、目标条与 {@code deep_state} 帧共用同一份）。
 * <p>帧里也直接序列化本视图，故字段名与取值口径必须与改造前逐键一致。
 */
@Schema(description = "深度执行目标视图（右栏/目标条/deep_state 帧共用）")
public record GoalVo(
        @Schema(description = "目标 ID") String goalId,
        @Schema(description = "目标状态：RUNNING/QUEUED/PAUSED/ACHIEVED/FAILED/CANCELLED") String status,
        @Schema(description = "执行阶段") String phase,
        @Schema(description = "续跑阶段（无续跑信息为 null）") String stage,
        @Schema(description = "目标正文（用户可编辑）") String objective,
        @Schema(description = "目标正文版本号（每次编辑 +1）") Integer objectiveVersion,
        @Schema(description = "已跑轮次") long round,
        @Schema(description = "轮次上限（固定 20）") int maxRounds,
        @Schema(description = "暂停/失败时给用户的下一步提示（无提示为 null）") String hint,
        @Schema(description = "结束原因码") String endReason,
        @Schema(description = "阻塞原因") String blockedReason,
        @Schema(description = "等待原因") String waitingReason,
        @Schema(description = "失败分类") String errorClass,
        @Schema(description = "第几次尝试") long attempt,
        @Schema(description = "连续无进展轮数") long noProgressRounds,
        @Schema(description = "本轮是否有人跟着跑（进程内实例在）") boolean live,
        @Schema(description = "是否待恢复（进程还在但心跳停了/排队过久）") boolean stale,
        @Schema(description = "首个轮次 ID（空串=尚未开跑）") String firstTurnId,
        @Schema(description = "最近轮次 ID（空串=尚未开跑）") String lastTurnId,
        @Schema(description = "最近事件 ID（过程面板增量游标）") Long lastEventId,
        @Schema(description = "下一轮计划时刻（ISO 字符串）") String nextRunAt,
        @Schema(description = "预算用量") GoalBudgetVo budget,
        @Schema(description = "收尾结论（未收尾为 null）") GoalOutcomeVo outcome,
        @Schema(description = "已通过的核验证据条数") int evidenceCount,
        @Schema(description = "创建时刻（ISO 字符串）") String createdAt,
        @Schema(description = "开始执行时刻（ISO 字符串）") String startedAt,
        @Schema(description = "结束时刻（ISO 字符串）") String endedAt) {
}
