package com.wenqu.ai.vo.kb;

/** 概览汇总统计。 */
public record KbOverviewStatsVo(int kbCount, long docCount, long chunkCount, long hit90d, long attentionCount) {
}
