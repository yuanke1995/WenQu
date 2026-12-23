package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

/** 关键词索引状态。 */
@Schema(description = "关键词索引状态")
public record SearchIndexStatsVo(
        @Schema(description = "当前引擎：meilisearch / mysql") String engine,
        @Schema(description = "索引当前是否可用") boolean available,
        @Schema(description = "不可用原因（可用为 null）") String unavailableReason,
        @Schema(description = "索引内文档数") long indexedCount,
        @Schema(description = "写入失败累计次数") long writeFailCount,
        @Schema(description = "MySQL 侧有效分块数（-1=统计失败）") long mysqlCount,
        @Schema(description = "全量重建是否进行中") boolean reindexing) {
}
