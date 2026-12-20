package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 执行追踪分页结果。 */
@Schema(description = "执行追踪分页结果")
public record TracePageVo(
        @Schema(description = "本页记录") List<TraceRowVo> rows,
        @Schema(description = "符合筛选条件的总数") long total,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size) {
}
