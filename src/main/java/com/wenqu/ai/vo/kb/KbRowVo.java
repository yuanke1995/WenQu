package com.wenqu.ai.vo.kb;

import com.wenqu.ai.model.KnowledgeBase;

import java.time.LocalDateTime;

/** 知识库列表行（含文档数；卡片与编辑弹窗共用）。 */
public record KbRowVo(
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
        int docCount) {

    /** 从实体 + 文档数映射。 */
    public static KbRowVo of(KnowledgeBase kb, int docCount) {
        if (kb == null) return null;
        return new KbRowVo(
                kb.getId(), kb.getName(), kb.getDescription(), kb.getIcon(),
                kb.getQueryParams(), kb.getParseParams(), kb.getEmbeddingRef(), kb.getEmbeddingDimensions(),
                kb.getGraphEnabled(), kb.getGraphModelRef(), kb.getIsDefault(), kb.getBuiltin(),
                kb.getArchived() == null ? 0 : kb.getArchived(), kb.getCreatedBy(),
                kb.getCreateTime(), kb.getUpdateTime(), docCount);
    }
}
