package com.wenqu.ai.vo.graph;

/** 图谱视图边（同一主体/谓词/客体合并带计数）。 */
public record GraphViewEdgeVo(String source, String target, String predicate, int count) {
}
