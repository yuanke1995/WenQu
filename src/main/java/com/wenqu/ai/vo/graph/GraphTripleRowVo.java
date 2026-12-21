package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 三元组清单行。 */
@Schema(description = "三元组清单行（带来源文档）")
public record GraphTripleRowVo(
        @Schema(description = "三元组 ID")
        String id,
        @Schema(description = "主语实体名")
        String subject,
        @Schema(description = "谓词")
        String predicate,
        @Schema(description = "宾语实体名")
        String object,
        @Schema(description = "来源文档名")
        String doc,
        @Schema(description = "来源知识块 ID")
        String chunkId) {
}
