package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 回答引用里点开的知识块详情（只给正文与块内图，不外发文档元数据）。 */
@Schema(description = "引用来源的知识块详情")
public record KnowledgeDetailVo(
        @Schema(description = "知识块 ID") String id,
        @Schema(description = "所属文档 ID") String docId,
        @Schema(description = "章节标题") String title,
        @Schema(description = "章节路径（标题链）") String titlePath,
        @Schema(description = "块正文") String content,
        @Schema(description = "块在文档中的序号") Integer chunkIndex,
        @Schema(description = "块内图片（已签名地址）") List<String> images) {
}
