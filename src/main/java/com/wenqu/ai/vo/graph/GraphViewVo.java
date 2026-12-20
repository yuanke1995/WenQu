package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 图谱视图（画图数据）。 */
@Schema(description = "图谱视图（画图数据）")
public record GraphViewVo(
        @Schema(description = "库内总量")
        GraphViewTotalsVo totals,
        @Schema(description = "本次取的前 N 个实体")
        int limit,
        @Schema(description = "实体总数是否超过 limit（超出说明视图只是采样）")
        boolean truncated,
        @Schema(description = "节点（按度数降序）")
        List<GraphViewNodeVo> nodes,
        @Schema(description = "边（同一主谓宾合并带计数）")
        List<GraphViewEdgeVo> edges) {
}
