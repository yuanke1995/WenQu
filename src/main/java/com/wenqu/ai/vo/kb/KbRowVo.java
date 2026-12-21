package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.KnowledgeBase;

import java.time.LocalDateTime;

/** 知识库列表行（含文档数；卡片与编辑弹窗共用）。 */
@Schema(description = "知识库列表行（含文档数；卡片与编辑弹窗共用）")
public record KbRowVo(
        @Schema(description = "知识库 ID")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "描述")
        String description,
        @Schema(description = "图标（wenqu=品牌标 / emoji / 空=默认库图标）")
        String icon,
        @Schema(description = "检索参数覆盖 JSON（空=跟随库级默认）")
        String queryParams,
        @Schema(description = "解析参数覆盖 JSON（空=跟随库级默认）")
        String parseParams,
        @Schema(description = "绑定的向量模型引用 providerId/modelId（空=未绑定）")
        String embeddingRef,
        @Schema(description = "向量维度（未绑定为空）")
        Integer embeddingDimensions,
        @Schema(description = "知识图谱开关：1=开 0=关")
        Integer graphEnabled,
        @Schema(description = "图谱抽取模型引用（空=回落库主个人默认模型）")
        String graphModelRef,
        @Schema(description = "是否默认库：1=是 0=否")
        Integer isDefault,
        @Schema(description = "是否官方内置库：1=是 0=否")
        Integer builtin,
        @Schema(description = "是否归档：1=是 0=否")
        int archived,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime,
        @Schema(description = "本库文档数（不含回收站）")
        int docCount) {

    /** 从实体 + 文档数映射。 */
    public static KbRowVo of(KnowledgeBase kb, int docCount) {
        if (kb == null){ return null; }
        return new KbRowVo(
                kb.getId(), kb.getName(), kb.getDescription(), kb.getIcon(),
                kb.getQueryParams(), kb.getParseParams(), kb.getEmbeddingRef(), kb.getEmbeddingDimensions(),
                kb.getGraphEnabled(), kb.getGraphModelRef(), kb.getIsDefault(), kb.getBuiltin(),
                kb.getArchived() == null ? 0 : kb.getArchived(), kb.getCreatedBy(),
                kb.getCreateTime(), kb.getUpdateTime(), docCount);
    }
}
