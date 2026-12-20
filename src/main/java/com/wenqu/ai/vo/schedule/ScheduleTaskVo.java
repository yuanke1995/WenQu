package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 调度中心内置周期任务的状态行。 */
@Schema(description = "调度中心内置周期任务状态")
public record ScheduleTaskVo(
        @Schema(description = "任务名（触发与日志查询的键）") String name,
        @Schema(description = "任务说明") String desc,
        @Schema(description = "间隔配置键（null=内置节拍，不可调）") String configKey,
        @Schema(description = "间隔是否可经设置页调整") boolean editable,
        @Schema(description = "暂停代价说明（null=无特别代价）") String pauseRisk,
        @Schema(description = "当前间隔（毫秒；≤0 表示已暂停）") long intervalMs,
        @Schema(description = "该任务专属可调参数键（仅 schema 可编辑项）") List<String> relatedKeys,
        @Schema(description = "是否已暂停") boolean paused,
        @Schema(description = "是否正在执行") boolean running,
        @Schema(description = "最近触发方式：schedule / manual / 空串=从未触发") String lastTrigger,
        @Schema(description = "最近开始时刻（毫秒时间戳）") long lastRunAt,
        @Schema(description = "最近结束时刻（毫秒时间戳）") long lastFinishedAt,
        @Schema(description = "最近一次是否成功（从未执行为 null）") Boolean lastSuccess,
        @Schema(description = "最近一次耗时（毫秒）") long lastDurationMs,
        @Schema(description = "最近一次失败原因（成功或从未执行为 null）") String lastError,
        @Schema(description = "累计成功次数") long successCount,
        @Schema(description = "累计失败次数") long failCount,
        @Schema(description = "下次应执行时刻（毫秒时间戳；已暂停为 null）") Long nextDueAt,
        @Schema(description = "快照生成时刻（毫秒时间戳，前端据此算剩余时间）") long now) {
}
