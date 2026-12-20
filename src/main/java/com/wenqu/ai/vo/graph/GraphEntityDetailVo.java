package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 实体详情（三元组 + 按谓词/文档分组）。 */
@Schema(description = "实体详情（三元组 + 两种聚合视图）")
public record GraphEntityDetailVo(
        @Schema(description = "实体基本信息")
        GraphEntityVo entity,
        @Schema(description = "度数（该实体参与的三元组条数）")
        int degree,
        @Schema(description = "该实体的全部三元组（主客两侧）")
        List<GraphEntityTripleVo> triples,
        @Schema(description = "按谓词分组的聚合（动态结构）")
        Object groupedByPredicate,
        @Schema(description = "按来源文档分组的聚合（动态结构）")
        Object groupedByDoc) {
}
