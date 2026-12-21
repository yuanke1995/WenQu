package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱视图节点。 */
@Schema(description = "图谱视图节点")
public record GraphViewNodeVo(
        @Schema(description = "实体 ID")
        String id,
        @Schema(description = "实体名")
        String name,
        @Schema(description = "度数（关联三元组条数）")
        Integer degree,
        @Schema(description = "提及次数（邻域中心无此值）")
        Integer mentionCount,
        @Schema(description = "实体类型（未标注为「其他」）")
        String type) {
}
