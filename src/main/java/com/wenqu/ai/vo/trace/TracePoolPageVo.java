package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 采样池分页结果。 */
@Schema(description = "采样池分页结果")
public record TracePoolPageVo(
        @Schema(description = "本页样本") List<TracePoolRowVo> rows,
        @Schema(description = "总数") long total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size) {
}
