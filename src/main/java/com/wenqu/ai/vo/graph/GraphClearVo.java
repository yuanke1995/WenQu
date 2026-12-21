package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 清空图谱结果（删除的三元组与实体条数）。 */
@Schema(description = "清空图谱结果")
public record GraphClearVo(
        @Schema(description = "删除的三元组条数")
        int triples,
        @Schema(description = "删除的实体条数")
        int entities) {
}
