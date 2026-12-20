package com.wenqu.ai.vo.graph;

/** 图谱视图节点。 */
public record GraphViewNodeVo(String id, String name, Integer degree, Integer mentionCount, String type) {
}
