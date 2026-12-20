package com.wenqu.ai.vo.graph;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 图谱状态（构建中时带进度，否则只有 building/entities/triples）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record GraphStatusVo(
        boolean building,
        Integer total,
        Integer done,
        Integer failed,
        Integer extracted,
        String startedAt,
        Long entities,
        Long triples) {
}
