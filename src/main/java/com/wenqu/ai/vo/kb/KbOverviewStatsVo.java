package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 概览汇总统计。 */
@Schema(description = "知识库概览汇总统计")
public record KbOverviewStatsVo(
        @Schema(description = "知识库总数")
        int kbCount,
        @Schema(description = "文档总数")
        long docCount,
        @Schema(description = "知识块总数")
        long chunkCount,
        @Schema(description = "近 90 天命中总次数")
        long hit90d,
        @Schema(description = "需要关注的知识库数")
        long attentionCount) {
}
