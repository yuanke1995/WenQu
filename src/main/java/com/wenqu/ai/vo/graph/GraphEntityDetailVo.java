package com.wenqu.ai.vo.graph;

import java.util.List;
import java.util.Map;

/** 实体详情（三元组 + 按谓词/文档分组）。 */
public record GraphEntityDetailVo(
        GraphEntityVo entity,
        int degree,
        List<GraphEntityTripleVo> triples,
        Object groupedByPredicate,
        Object groupedByDoc) {
}
