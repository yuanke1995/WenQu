package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 定时任务近 7 天健康度。 */
@Schema(description = "定时任务近 7 天健康度")
public record ScheduledJobHealthVo(
        @Schema(description = "近 7 天执行次数") int runs7d,
        @Schema(description = "近 7 天失败次数") int failed7d,
        @Schema(description = "近 7 天成功率（百分比；无完成记录为 null）") Integer successRate7d,
        @Schema(description = "连续失败次数") int consecutiveFailures,
        @Schema(description = "最近若干轮的状态（旧→新，取值 succeeded/failed）") List<String> recentRuns) {
}
