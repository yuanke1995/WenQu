package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

/** 文档健康度的逐库行。 */
@Schema(description = "文档健康度逐库行（文档态分布 + 块规模）")
public record DocumentHealthRowVo(
        @Schema(description = "知识库 ID；__orphan__ 表示无文档归属的孤儿块") String kbId,
        @Schema(description = "知识库显示名（未知库会标注）") String kbName,
        @Schema(description = "是否官方内置库") boolean builtin,
        @Schema(description = "文档总数（含回收站）") long docTotal,
        @Schema(description = "生效中的文档数") long docActive,
        @Schema(description = "已弃用的文档数") long docDeprecated,
        @Schema(description = "解析中的文档数") long docParsing,
        @Schema(description = "解析失败的文档数") long docFailed,
        @Schema(description = "知识块总数") long chunkTotal,
        @Schema(description = "尚未向量化的块数") long chunkNoVector,
        @Schema(description = "回收站文档的块数（不参与关键词索引）") long chunkRecycled) {
}
