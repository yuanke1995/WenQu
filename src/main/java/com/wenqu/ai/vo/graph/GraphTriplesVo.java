package com.wenqu.ai.vo.graph;

import java.util.List;

/** 三元组分页。 */
public record GraphTriplesVo(List<GraphTripleRowVo> rows, long total, int page, int size) {
}
