package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

/** 定时任务页头总览。 */
@Schema(description = "定时任务页头总览")
public record ScheduledJobOverviewVo(
        @Schema(description = "任务总数") int total,
        @Schema(description = "启用中的任务数") int enabled,
        @Schema(description = "正在执行的任务数") int running,
        @Schema(description = "今日已执行次数") int todayRuns,
        @Schema(description = "今日待执行次数") int todayDue,
        @Schema(description = "近 7 天执行次数") int runs7d,
        @Schema(description = "近 7 天失败次数") int failed7d,
        @Schema(description = "近 7 天成功率（百分比；无完成记录为 null）") Integer successRate7d,
        @Schema(description = "需要关注的任务数（连续失败 ≥2 或最近一次失败）") int attention,
        @Schema(description = "最近一次待执行时刻（ISO 字符串；无待执行为 null）") String nextRunAt) {
}
