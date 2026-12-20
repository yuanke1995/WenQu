package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 调度中心内置任务的执行日志行。 */
@Schema(description = "内置任务执行日志行")
public record ScheduleRunLogVo(
        @Schema(description = "日志 ID") String id,
        @Schema(description = "任务名") String taskName,
        @Schema(description = "触发方式：schedule / manual") String triggerType,
        @Schema(description = "是否成功：1=成功 0=失败") Integer success,
        @Schema(description = "失败原因（成功为 null）") String errorMsg,
        @Schema(description = "耗时（毫秒）") Long durationMs,
        @Schema(description = "开始时刻") LocalDateTime startedAt,
        @Schema(description = "结束时刻") LocalDateTime finishedAt) {
}
