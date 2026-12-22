package com.wenqu.ai.vo.kb;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 知识库概览行（列表行 + 健康/回收/命中/智能体引用/图谱）。 */
@Schema(description = "知识库概览行（列表行 + 健康/回收/命中/智能体引用/图谱）")
public record KbOverviewRowVo(
        @Schema(description = "知识库 ID")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "描述")
        String description,
        @Schema(description = "图标（wenqu=品牌标 / emoji / 空=默认）")
        String icon,
        @Schema(description = "检索参数覆盖 JSON（空=跟随库级默认）")
        String queryParams,
        @Schema(description = "解析参数覆盖 JSON（空=跟随库级默认）")
        String parseParams,
        @Schema(description = "绑定的向量模型引用（空=未绑定）")
        String embeddingRef,
        @Schema(description = "向量维度")
        Integer embeddingDimensions,
        @Schema(description = "知识图谱开关：1=开 0=关")
        Integer graphEnabled,
        @Schema(description = "图谱抽取模型引用（空=回落库主默认模型）")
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
        @Schema(description = "文档数（不含回收站）")
        int docCount,
        @Schema(description = "文档总数（含回收站）")
        long docTotal,
        @Schema(description = "生效中文档数")
        long docActive,
        @Schema(description = "解析中文档数")
        long docParsing,
        @Schema(description = "解析失败文档数")
        long docFailed,
        @Schema(description = "已弃用文档数")
        long docDeprecated,
        @Schema(description = "知识块总数")
        long chunkTotal,
        @Schema(description = "回收站文档数")
        long recycleCount,
        @Schema(description = "近 90 天命中次数")
        long hit90d,
        @Schema(description = "最近一次被命中的时刻（从未命中为空）")
        LocalDateTime lastUsedAt,
        @Schema(description = "引用本库的智能体数")
        int agentRefCount,
        @Schema(description = "是否未绑定向量模型")
        boolean noEmbedding,
        @Schema(description = "是否需要关注（有失败/解析中/未绑定向量的库）")
        boolean needAttention,
        @Schema(description = "图谱统计")
        KbGraphStatVo graph) {
}
