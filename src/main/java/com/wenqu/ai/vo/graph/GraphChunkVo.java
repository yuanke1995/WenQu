package com.wenqu.ai.vo.graph;

/** 图谱溯源的知识块（超长时截断）。 */
public record GraphChunkVo(
        String id,
        String docId,
        String doc,
        Integer chunkIndex,
        String title,
        String titlePath,
        String content,
        boolean truncated) {
}
