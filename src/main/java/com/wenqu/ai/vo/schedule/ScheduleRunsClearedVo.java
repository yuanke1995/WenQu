package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

/** 清空执行日志的结果。 */
@Schema(description = "清空执行日志的结果")
public record ScheduleRunsClearedVo(
        @Schema(description = "删除的日志条数") long deleted) {
}
