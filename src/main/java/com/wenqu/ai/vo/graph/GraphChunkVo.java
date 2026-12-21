package com.wenqu.ai.vo.graph;

import io.swagger.v3.oas.annotations.media.Schema;

/** 图谱溯源的知识块（超长时截断）。 */
@Schema(description = "图谱溯源的知识块")
public record GraphChunkVo(
        @Schema(description = "知识块 ID")
        String id,
        @Schema(description = "所属文档 ID")
        String docId,
        @Schema(description = "文档文件名")
        String doc,
        @Schema(description = "块在文档内的序号")
        Integer chunkIndex,
        @Schema(description = "块标题")
        String title,
        @Schema(description = "章节标题路径")
        String titlePath,
        @Schema(description = "块正文（超长时截断）")
        String content,
        @Schema(description = "正文是否被截断")
        boolean truncated) {
}
