package com.wenqu.ai.vo.graph;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱状态（构建中时带进度，否则只有 building/entities/triples）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "图谱状态（构建中时带进度）")
public record GraphStatusVo(
        @Schema(description = "是否正在构建")
        boolean building,
        @Schema(description = "待抽取文档数（未构建过为 null）")
        Integer total,
        @Schema(description = "已完成文档数（未构建过为 null）")
        Integer done,
        @Schema(description = "失败文档数（未构建过为 null）")
        Integer failed,
        @Schema(description = "已抽出的三元组数（未构建过为 null）")
        Integer extracted,
        @Schema(description = "构建开始时刻（未构建过为 null）")
        String startedAt,
        @Schema(description = "库内实体总数")
        Long entities,
        @Schema(description = "库内三元组总数")
        Long triples) {
}
