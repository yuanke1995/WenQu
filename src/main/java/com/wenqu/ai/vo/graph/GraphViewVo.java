package com.wenqu.ai.vo.graph;

import java.util.List;

/** 图谱视图（画图数据）。 */
public record GraphViewVo(
        GraphViewTotalsVo totals,
        int limit,
        boolean truncated,
        List<GraphViewNodeVo> nodes,
        List<GraphViewEdgeVo> edges) {
}
