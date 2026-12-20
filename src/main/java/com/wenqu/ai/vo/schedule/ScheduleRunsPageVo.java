package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 内置任务执行日志分页。 */
@Schema(description = "内置任务执行日志分页")
public record ScheduleRunsPageVo(
        @Schema(description = "本页日志") List<ScheduleRunLogVo> rows,
        @Schema(description = "总条数") long total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size) {
}
