package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 工具外溢原文的服务端关键字检索结果。 */
@Schema(description = "工具外溢原文的关键字检索结果")
public record HitlToolOutputSearchVo(
        @Schema(description = "产出该原文的工具名") String tool,
        @Schema(description = "工具当时产出的整份字数") int chars,
        @Schema(description = "盘上这份的字数") int size,
        @Schema(description = "检索关键字（去空白后）") String q,
        @Schema(description = "命中总处数") int total,
        @Schema(description = "扫描的总行数") long lines,
        @Schema(description = "命中明细（最多 200 处）") List<HitlToolOutputHitVo> matches,
        @Schema(description = "是否因命中过多而截断明细") boolean limited,
        @Schema(description = "是否属于带外输出") boolean outOfBand) {
}
