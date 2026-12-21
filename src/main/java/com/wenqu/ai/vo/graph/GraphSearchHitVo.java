package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 实体搜索命中。 */
@Schema(description = "实体搜索命中")
public record GraphSearchHitVo(
        @Schema(description = "实体 ID")
        String id,
        @Schema(description = "实体名")
        String name,
        @Schema(description = "提及次数（按此倒序）")
        int mentionCount) {
}
