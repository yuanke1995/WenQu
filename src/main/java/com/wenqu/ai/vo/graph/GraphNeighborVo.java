package com.wenqu.ai.vo.graph;

import java.util.List;

/** 实体邻域子图。 */
public record GraphNeighborVo(
        GraphViewNodeVo center,
        List<GraphViewNodeVo> nodes,
        List<GraphViewEdgeVo> edges) {
}
