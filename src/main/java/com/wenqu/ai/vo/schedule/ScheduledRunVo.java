package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

/** 定时任务的一次执行记录。 */
@Schema(description = "定时任务的一次执行记录")
public record ScheduledRunVo(
        @Schema(description = "执行记录 ID") String id,
        @Schema(description = "所属任务 ID") String jobId,
        @Schema(description = "绑定的会话 ID") String sessionId,
        @Schema(description = "触发方式：schedule=定时 / manual=手动 / retry=重试") String trigger,
        @Schema(description = "第几次尝试（首次为 1）") int attempt,
        @Schema(description = "状态：running / succeeded / failed") String status,
        @Schema(description = "回答正文（成功时有值）") String answer,
        @Schema(description = "失败原因（失败时有值）") String error,
        @Schema(description = "开始时刻（ISO 字符串）") String startedAt,
        @Schema(description = "结束时刻（ISO 字符串）") String finishedAt,
        @Schema(description = "耗时（毫秒）") Long durationMs) {
}
