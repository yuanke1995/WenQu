package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.KnowledgeBase;

import java.time.LocalDateTime;

/** 知识库摘要（洞察/API brief 共用）。 */
@Schema(description = "知识库摘要（洞察/对外 API 共用）")
public record KbBriefVo(
        @Schema(description = "知识库 ID")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "描述")
        String description,
        @Schema(description = "图标（wenqu=品牌标 / emoji / 空=默认）")
        String icon,
        @Schema(description = "是否默认库：1=是 0=否")
        Integer isDefault,
        @Schema(description = "是否官方内置库：1=是 0=否")
        Integer builtin,
        @Schema(description = "是否归档：1=是 0=否")
        int archived,
        @Schema(description = "绑定的向量模型引用 providerId/modelId（空=未绑定）")
        String embeddingRef,
        @Schema(description = "知识图谱开关：1=开 0=关")
        Integer graphEnabled,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    public static KbBriefVo of(KnowledgeBase kb) {
        if (kb == null){ return null; }
        return new KbBriefVo(kb.getId(), kb.getName(), kb.getDescription(), kb.getIcon(),
                kb.getIsDefault(), kb.getBuiltin(), kb.getArchived() == null ? 0 : kb.getArchived(),
                kb.getEmbeddingRef(), kb.getGraphEnabled(), kb.getUpdateTime());
    }
}
