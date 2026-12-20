package com.wenqu.ai.vo.graph;

/** 实体详情里的三元组行（含对端与溯源字段，与改造前逐键一致）。 */
public record GraphEntityTripleVo(
        String id,
        String subjectId,
        String subject,
        String predicate,
        String objectId,
        String object,
        String otherId,
        String other,
        String doc,
        String docId,
        String chunkId,
        Integer chunkIndex) {
}
