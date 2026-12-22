package com.wenqu.ai.vo.graph;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 实体邻域子图。 */
@Schema(description = "实体邻域子图（与视图同构）")
public record GraphNeighborVo(
        @Schema(description = "中心实体（排在最前，供渲染层强调）")
        GraphViewNodeVo center,
        @Schema(description = "邻域节点")
        List<GraphViewNodeVo> nodes,
        @Schema(description = "邻域边（同一主谓宾合并带计数）")
        List<GraphViewEdgeVo> edges) {
}
