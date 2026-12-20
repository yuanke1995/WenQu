package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话滚动历史摘要（上下文压缩产物）。 */
@Schema(description = "会话滚动历史摘要（已压缩部分的摘要文本）")
public record SessionHistorySummaryVo(
        @Schema(description = "摘要文本（空=尚未压缩）") String summary,
        @Schema(description = "摘要占用的 tokens 估算") int summaryTokens,
        @Schema(description = "摘要已覆盖到的最大消息 sequence（0=未压缩）") long untilSeq,
        @Schema(description = "摘要之后保留的原始轮数") int keepTurns) {
}
