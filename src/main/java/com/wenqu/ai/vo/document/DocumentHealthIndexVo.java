package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

/** 关键词索引漂移信号。 */
@Schema(description = "关键词索引漂移信号（索引内条数 vs 有效块数）")
public record DocumentHealthIndexVo(
        @Schema(description = "关键词引擎：mysql=库内匹配 meilisearch=外部索引") String engine,
        @Schema(description = "外部索引是否可用（mysql 引擎恒 false）") boolean available,
        @Schema(description = "索引内文档数（-1=拉取失败，不参与漂移判定）") long indexedCount,
        @Schema(description = "库内有效块数") long mysqlCount,
        @Schema(description = "两者是否不一致（不一致说明索引需要重建）") boolean drift) {
}
