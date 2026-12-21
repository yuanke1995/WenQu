package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱视图边（同一主体/谓词/客体合并带计数）。 */
@Schema(description = "图谱视图边")
public record GraphViewEdgeVo(
        @Schema(description = "主语实体 ID")
        String source,
        @Schema(description = "宾语实体 ID")
        String target,
        @Schema(description = "谓词")
        String predicate,
        @Schema(description = "该关系在库内出现的次数")
        int count) {
}
