package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 实体详情里的三元组行（含对端与溯源字段，与改造前逐键一致）。 */
@Schema(description = "实体详情里的三元组行")
public record GraphEntityTripleVo(
        @Schema(description = "三元组 ID")
        String id,
        @Schema(description = "主语实体 ID")
        String subjectId,
        @Schema(description = "主语实体名")
        String subject,
        @Schema(description = "谓词（关系名）")
        String predicate,
        @Schema(description = "宾语实体 ID")
        String objectId,
        @Schema(description = "宾语实体名")
        String object,
        @Schema(description = "关系对端实体 ID（当前实体在主语位时为宾语，反之为主语）")
        String otherId,
        @Schema(description = "关系对端实体名")
        String other,
        @Schema(description = "来源文档名")
        String doc,
        @Schema(description = "来源文档 ID")
        String docId,
        @Schema(description = "来源知识块 ID")
        String chunkId,
        @Schema(description = "来源块在文档内的序号")
        Integer chunkIndex) {
}
