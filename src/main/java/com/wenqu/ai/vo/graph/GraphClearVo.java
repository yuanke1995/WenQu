package com.wenqu.ai.vo.graph;

/** 清空图谱结果（删除的三元组与实体条数）。 */
public record GraphClearVo(int triples, int entities) {
}
