package com.wenqu.ai.vo.graph;

/** 三元组清单行。 */
public record GraphTripleRowVo(
        String id,
        String subject,
        String predicate,
        String object,
        String doc,
        String chunkId) {
}
