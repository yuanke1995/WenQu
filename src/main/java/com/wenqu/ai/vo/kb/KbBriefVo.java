package com.wenqu.ai.vo.kb;

import com.wenqu.ai.model.KnowledgeBase;

import java.time.LocalDateTime;

/** 知识库摘要（洞察/API brief 共用）。 */
public record KbBriefVo(
        String id,
        String name,
        String description,
        String icon,
        Integer isDefault,
        Integer builtin,
        int archived,
        String embeddingRef,
        Integer graphEnabled,
        LocalDateTime updateTime) {

    public static KbBriefVo of(KnowledgeBase kb) {
        if (kb == null) return null;
        return new KbBriefVo(kb.getId(), kb.getName(), kb.getDescription(), kb.getIcon(),
                kb.getIsDefault(), kb.getBuiltin(), kb.getArchived() == null ? 0 : kb.getArchived(),
                kb.getEmbeddingRef(), kb.getGraphEnabled(), kb.getUpdateTime());
    }
}
