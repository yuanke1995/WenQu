package com.wenqu.ai.vo.memory;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 长期记忆概览（正文 + 预算 + 日账清单）。 */
@Schema(description = "长期记忆概览")
public record MemoryOverviewVo(
        @Schema(description = "MEMORY.md 正文") String content,
        @Schema(description = "正文字符数") int size,
        @Schema(description = "正文 token 估算") int tokens,
        @Schema(description = "token 上限") int maxTokens,
        @Schema(description = "字符上限（由 token 上限折算）") int maxChars,
        @Schema(description = "是否已超上限") boolean over,
        @Schema(description = "正文是否非空（有记忆内容）") boolean exists,
        @Schema(description = "日账文件清单（新→旧，最多 400 条）") List<MemoryDailyRowVo> daily,
        @Schema(description = "最近一次合并时刻（从未合并为 null）") Object lastConsolidatedAt) {
}
