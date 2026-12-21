package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱视图总量。 */
@Schema(description = "图谱视图总量")
public record GraphViewTotalsVo(
        @Schema(description = "库内实体总数")
        Long entities,
        @Schema(description = "库内三元组总数")
        Long triples) {
}
