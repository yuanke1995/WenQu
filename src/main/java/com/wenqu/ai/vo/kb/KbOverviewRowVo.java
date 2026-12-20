package com.wenqu.ai.vo.kb;

import java.time.LocalDateTime;

/** 知识库概览行（列表行 + 健康/回收/命中/智能体引用/图谱）。 */
public record KbOverviewRowVo(
        String id,
        String name,
        String description,
        String icon,
        String queryParams,
        String parseParams,
        String embeddingRef,
        Integer embeddingDimensions,
        Integer graphEnabled,
        String graphModelRef,
        Integer isDefault,
        Integer builtin,
        int archived,
        String createdBy,
        LocalDateTime createTime,
        LocalDateTime updateTime,
        int docCount,
        long docTotal,
        long docActive,
        long docParsing,
        long docFailed,
        long docDeprecated,
        long chunkTotal,
        long recycleCount,
        long hit90d,
        LocalDateTime lastUsedAt,
        int agentRefCount,
        boolean noEmbedding,
        boolean needAttention,
        KbGraphStatVo graph) {
}
